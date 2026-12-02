package com.smarthealthfinance.insights.presentation.controller;

import com.jayway.jsonpath.JsonPath;
import com.smarthealthfinance.health.domain.enums.Confidence;
import com.smarthealthfinance.health.domain.enums.HealthDimension;
import com.smarthealthfinance.identity.IdentityTables;
import com.smarthealthfinance.insights.application.port.InsightStore;
import com.smarthealthfinance.insights.domain.enums.ActionKind;
import com.smarthealthfinance.insights.domain.enums.Importance;
import com.smarthealthfinance.insights.domain.enums.InsightDetector;
import com.smarthealthfinance.insights.domain.enums.InsightStatus;
import com.smarthealthfinance.insights.domain.model.ChangeLine;
import com.smarthealthfinance.insights.domain.model.Insight;
import com.smarthealthfinance.insights.domain.model.InsightAction;
import com.smarthealthfinance.insights.domain.model.InsightContent;
import com.smarthealthfinance.insights.domain.model.InsightEvidence;
import com.smarthealthfinance.insights.domain.model.InsightRefs;
import com.smarthealthfinance.insights.domain.service.InsightRules;
import com.smarthealthfinance.support.EntitlementTestSwitches;
import com.smarthealthfinance.support.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.smarthealthfinance.identity.IdentityFixtures.ISSUER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/**
 * O corte do Free nos Insights em todas as leituras e ações (ADR-0046 §9). Seis ativos na ordem da lista:
 * 0 spike (Importante), 1 saúde (Importante), 2 receita (Importante), 3 utilização de cartão (Importante, oculto),
 * 4 comerciante (oculto), 5 fatura vencida (alerta de risco fora dos 3: entra). Visíveis: 0, 1, 2 e 5.
 */
class InsightEntitlementsIT extends IntegrationTest {

	private static final String INSIGHTS = "/api/v1/workspaces/{id}/insights";
	private static final String INSIGHT = INSIGHTS + "/{insightId}";
	private static final String HIDDEN_A = "TITULO OCULTO DA UTILIZACAO";
	private static final String HIDDEN_B = "TITULO OCULTO DO COMERCIANTE";

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	InsightStore store;

	@Autowired
	PlatformTransactionManager transactionManager;

	private String workspace;
	private UUID spike;
	private UUID health;
	private UUID income;
	private UUID cardUtilization;
	private UUID merchant;
	private UUID overdue;

	@BeforeEach
	void setUp() throws Exception {
		IdentityTables.clean(jdbc);
		EntitlementTestSwitches.enforce(true);
		workspace = JsonPath.read(body(mvc.post().uri("/api/v1/users/me").with(ana()).exchange()), "$.workspaceId");
		spike = seed(InsightDetector.CATEGORY_SPIKE, Importance.IMPORTANT, 100, "Gasto em alimentação", "x",
				new InsightRefs("DINING_OUT", null, null, null, null), true);
		health = seed(InsightDetector.HEALTH_SCORE_CHANGE, Importance.IMPORTANT, 99, "Nota de saúde", "x",
				new InsightRefs(null, null, null, null, HealthDimension.CASH_FLOW), false);
		income = seed(InsightDetector.NEW_INCOME_SOURCE, Importance.IMPORTANT, 98, "Nova receita", "x",
				InsightRefs.none(), true);
		cardUtilization = seed(InsightDetector.CARD_UTILIZATION_HIGH, Importance.IMPORTANT, 97, HIDDEN_A, "x",
				new InsightRefs(null, null, null, null, HealthDimension.CASH_FLOW), true);
		merchant = seed(InsightDetector.NEW_RECURRING_MERCHANT, Importance.INFORMATIVE, 90, HIDDEN_B, "x",
				new InsightRefs("DINING_OUT", null, null, null, null), false);
		overdue = seed(InsightDetector.INVOICE_DUE, Importance.INFORMATIVE, 89, "Fatura vencida", "card|OVERDUE",
				InsightRefs.none(), false);
	}

	/** O job real roda junto: sem marcas pendentes não sobra trabalho assíncrono para a limpeza esperar. */
	@AfterEach
	void clearMarks() {
		jdbc.update("delete from insights_workspaces");
	}

	@Test
	void freeListShowsTheFirstThreePlusTheRiskAlertWithCountsOnlyOfTheVisible() throws Exception {
		MvcTestResult list = get(INSIGHTS);

		assertThat(list).hasStatus(HttpStatus.OK);
		String body = body(list);
		assertThat(JsonPath.<List<String>>read(body, "$.items[*].id"))
				.containsExactly(spike.toString(), health.toString(), income.toString(), overdue.toString());
		assertThat(JsonPath.<Integer>read(body, "$.totalItems")).isEqualTo(4);
		assertThat(JsonPath.<Boolean>read(body, "$.visibility.limited")).isTrue();
		assertThat(JsonPath.<Integer>read(body, "$.visibility.visible")).isEqualTo(4);
		assertThat(JsonPath.<Integer>read(body, "$.visibility.hidden")).isEqualTo(2);
		assertThat(JsonPath.<String>read(body, "$.visibility.requiredPlan")).isEqualTo("PLUS");
		assertThat(JsonPath.<Integer>read(body, "$.counts.all")).isEqualTo(4);
		assertThat(JsonPath.<Integer>read(body, "$.counts.important")).isEqualTo(3);
		assertThat(JsonPath.<Integer>read(body, "$.counts.spending")).isEqualTo(1);
		assertThat(JsonPath.<Integer>read(body, "$.counts.income")).isEqualTo(1);
		assertThat(JsonPath.<Integer>read(body, "$.counts.health")).isEqualTo(1);
		assertThat(JsonPath.<Integer>read(body, "$.counts.cards.count")).isEqualTo(1);
		assertThat(body).doesNotContain(HIDDEN_A, HIDDEN_B, cardUtilization.toString(), merchant.toString());
	}

	@Test
	void freeFiltersAndPaginationRunOverTheVisibleOnes() throws Exception {
		assertThat(JsonPath.<Integer>read(body(get(INSIGHTS + "?importance=IMPORTANT")), "$.totalItems"))
				.as("o quarto Importante está oculto").isEqualTo(3);
		assertThat(JsonPath.<Integer>read(body(get(INSIGHTS + "?type=CARDS")), "$.totalItems")).isEqualTo(1);
		String page = body(get(INSIGHTS + "?page=1&pageSize=3"));
		assertThat(JsonPath.<List<String>>read(page, "$.items[*].id")).containsExactly(overdue.toString());
		assertThat(JsonPath.<Integer>read(page, "$.totalItems")).isEqualTo(4);
		assertThat(JsonPath.<Integer>read(page, "$.page")).isEqualTo(1);
		String empty = body(get(INSIGHTS + "?page=2&pageSize=3"));
		assertThat(JsonPath.<List<String>>read(empty, "$.items[*].id")).isEmpty();
	}

	@Test
	void freeHighlightsAndTheNavigationBadgeUseOnlyTheVisible() throws Exception {
		String body = body(get(INSIGHTS + "/highlights"));

		assertThat(JsonPath.<Integer>read(body, "$.importantCount")).as("badge: 3 visíveis, não 4").isEqualTo(3);
		assertThat(JsonPath.<List<String>>read(body, "$.attention[*].id"))
				.containsExactly(spike.toString(), health.toString());
		assertThat(JsonPath.<List<String>>read(body, "$.changes[*].insightId"))
				.as("a linha do insight oculto não sai").containsExactly(spike.toString(), income.toString());
		assertThat(body).doesNotContain(HIDDEN_A, HIDDEN_B, cardUtilization.toString());
	}

	@Test
	void freeRelatedByDimensionAndInsideTheDetailListOnlyVisibleInsights() throws Exception {
		String byDimension = body(get(INSIGHTS + "/related?dimension=CASH_FLOW"));
		assertThat(JsonPath.<List<String>>read(byDimension, "$.items[*].id")).containsExactly(health.toString());
		assertThat(byDimension).doesNotContain(HIDDEN_A);

		MvcTestResult detail = get(INSIGHT, spike);
		assertThat(detail).hasStatus(HttpStatus.OK);
		assertThat(JsonPath.<List<String>>read(body(detail), "$.related[*].id"))
				.as("o comerciante com a mesma categoria está oculto").isEmpty();
		assertThat(body(detail)).doesNotContain(HIDDEN_B);
	}

	@Test
	void freeDetailAndActionsOfAHiddenInsightAreDeniedWithoutChangingAnything() throws Exception {
		String before = jdbc.queryForObject("select string_agg(i::text, '|' order by i.id) from insights i",
				String.class);

		for (MvcTestResult denied : List.of(get(INSIGHT, cardUtilization), post(INSIGHT + "/seen", merchant),
				post(INSIGHT + "/dismiss", cardUtilization), put(INSIGHT + "/feedback", merchant,
						"{\"value\": \"USEFUL\"}"))) {
			assertThat(denied).hasStatus(HttpStatus.FORBIDDEN);
			String body = body(denied);
			assertThat(JsonPath.<String>read(body, "$.code")).isEqualTo("ENTITLEMENT_REQUIRED");
			assertThat(JsonPath.<List<String>>read(body, "$.details[?(@.field=='entitlement')].code"))
					.containsExactly("INSIGHTS_FULL");
			assertThat(JsonPath.<List<String>>read(body, "$.details[?(@.field=='requiredPlan')].code"))
					.containsExactly("PLUS");
			assertThat(body).doesNotContain(HIDDEN_A, HIDDEN_B);
		}
		assertThat(jdbc.queryForObject("select string_agg(i::text, '|' order by i.id) from insights i",
				String.class)).isEqualTo(before);
	}

	@Test
	void freeCanStillActOnTheVisibleOnesAndDismissingOneRevealsTheNext() throws Exception {
		assertThat(post(INSIGHT + "/seen", spike)).hasStatus(HttpStatus.OK);
		assertThat(put(INSIGHT + "/feedback", health, "{\"value\": \"USEFUL\"}")).hasStatus(HttpStatus.OK);
		assertThat(post(INSIGHT + "/dismiss", spike)).hasStatus(HttpStatus.OK);

		String body = body(get(INSIGHTS));

		assertThat(JsonPath.<List<String>>read(body, "$.items[*].id"))
				.as("com o spike dispensado, o 3o ativo passa a ser a receita... e a utilização entra nos 3")
				.containsExactly(health.toString(), income.toString(), cardUtilization.toString(),
						overdue.toString());
		assertThat(JsonPath.<Integer>read(body, "$.visibility.hidden")).isEqualTo(1);
		assertThat(get(INSIGHT, cardUtilization)).hasStatus(HttpStatus.OK);
		assertThat(get(INSIGHT, merchant)).hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void dismissedInsightsAreNeverCut() throws Exception {
		jdbc.update("update insights set status = 'DISMISSED', dismissed_at = now(), status_changed_at = now() "
				+ "where id = ?", merchant);

		String dismissed = body(get(INSIGHTS + "?state=DISMISSED"));

		assertThat(JsonPath.<List<String>>read(dismissed, "$.items[*].id")).containsExactly(merchant.toString());
		assertThat(JsonPath.<Integer>read(dismissed, "$.totalItems")).isEqualTo(1);
		assertThat(get(INSIGHT, merchant)).as("o detalhe de um dispensado não é cortado").hasStatus(HttpStatus.OK);
		assertThat(JsonPath.<Integer>read(body(get(INSIGHTS)), "$.visibility.hidden")).isEqualTo(1);
	}

	@Test
	void plusSeesEverythingInEveryRead() throws Exception {
		assertThat(mvc.post().uri("/api/v1/workspaces/{id}/subscription/trial", workspace).with(ana()).exchange())
				.hasStatus(HttpStatus.CREATED);

		String list = body(get(INSIGHTS));
		assertThat(JsonPath.<Integer>read(list, "$.totalItems")).isEqualTo(6);
		assertThat(JsonPath.<Boolean>read(list, "$.visibility.limited")).isFalse();
		assertThat(JsonPath.<Integer>read(list, "$.visibility.visible")).isEqualTo(6);
		assertThat(JsonPath.<Integer>read(list, "$.visibility.hidden")).isZero();
		assertThat(JsonPath.<Object>read(list, "$.visibility.requiredPlan")).isNull();
		assertThat(JsonPath.<Integer>read(list, "$.counts.all")).isEqualTo(6);
		assertThat(JsonPath.<Integer>read(list, "$.counts.important")).isEqualTo(4);
		assertThat(JsonPath.<Integer>read(body(get(INSIGHTS + "/highlights")), "$.importantCount")).isEqualTo(4);
		assertThat(get(INSIGHT, cardUtilization)).hasStatus(HttpStatus.OK);
		assertThat(JsonPath.<List<String>>read(body(get(INSIGHT, spike)), "$.related[*].id"))
				.containsExactly(merchant.toString());
		assertThat(post(INSIGHT + "/seen", merchant)).hasStatus(HttpStatus.OK);
		assertThat(JsonPath.<List<String>>read(body(get(INSIGHTS + "/related?dimension=CASH_FLOW")), "$.items[*].id"))
				.containsExactly(health.toString(), cardUtilization.toString());
	}

	@Test
	void withTheFlagOffEveryoneKeepsSeeingEverything() throws Exception {
		EntitlementTestSwitches.enforce(false);

		String list = body(get(INSIGHTS));

		assertThat(JsonPath.<Integer>read(list, "$.totalItems")).isEqualTo(6);
		assertThat(JsonPath.<Boolean>read(list, "$.visibility.limited")).isFalse();
		assertThat(get(INSIGHT, merchant)).hasStatus(HttpStatus.OK);
	}

	@Test
	void unavailableModuleAppliesTheFreeRuleWithoutAnError() throws Exception {
		assertThat(mvc.post().uri("/api/v1/workspaces/{id}/subscription/trial", workspace).with(ana()).exchange())
				.hasStatus(HttpStatus.CREATED);
		EntitlementTestSwitches.failReads(true);

		MvcTestResult list = get(INSIGHTS);

		assertThat(list).hasStatus(HttpStatus.OK);
		String body = body(list);
		assertThat(JsonPath.<Integer>read(body, "$.totalItems")).isEqualTo(4);
		assertThat(JsonPath.<Boolean>read(body, "$.visibility.limited")).isTrue();
		assertThat(body).doesNotContain(HIDDEN_A, HIDDEN_B);
		assertThat(get(INSIGHTS + "/highlights")).hasStatus(HttpStatus.OK);
		assertThat(get(INSIGHT, merchant)).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(get(INSIGHT, spike)).hasStatus(HttpStatus.OK);
	}

	/**
	 * A falha vem de dentro do leitor real (o repositório de assinaturas lança, com ou sem erro SQL que aborta a transação
	 * do Postgres), não de um wrapper do leitor: a transação do caso de uso segue válida, o corte é o do Free e a ação
	 * grava.
	 */
	@ParameterizedTest
	@EnumSource(value = EntitlementTestSwitches.RepositoryFailure.class, names = { "THROW", "SQL_ERROR" })
	void realReaderFailureInsideTheTransactionAppliesTheFreeRule(EntitlementTestSwitches.RepositoryFailure failure)
			throws Exception {
		assertThat(mvc.post().uri("/api/v1/workspaces/{id}/subscription/trial", workspace).with(ana()).exchange())
				.hasStatus(HttpStatus.CREATED);
		EntitlementTestSwitches.failRepository(failure);

		MvcTestResult list = get(INSIGHTS);
		assertThat(list).hasStatus(HttpStatus.OK);
		assertThat(JsonPath.<Integer>read(body(list), "$.totalItems")).isEqualTo(4);
		assertThat(JsonPath.<Boolean>read(body(list), "$.visibility.limited")).isTrue();
		assertThat(body(list)).doesNotContain(HIDDEN_A, HIDDEN_B);

		assertThat(get(INSIGHT, spike)).hasStatus(HttpStatus.OK);
		assertThat(get(INSIGHT, merchant)).hasStatus(HttpStatus.FORBIDDEN);

		assertThat(post(INSIGHT + "/seen", spike)).hasStatus(HttpStatus.OK);
		assertThat(jdbc.queryForObject("select seen_at is not null from insights where id = ?", Boolean.class, spike))
				.as("a ação gravou: a transação não ficou rollback-only").isTrue();
		assertThat(post(INSIGHT + "/dismiss", merchant)).hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void subscriptionOfAnotherCatalogVersionAppliesTheFreeRuleWithoutAnError() throws Exception {
		assertThat(mvc.post().uri("/api/v1/workspaces/{id}/subscription/trial", workspace).with(ana()).exchange())
				.hasStatus(HttpStatus.CREATED);
		jdbc.update("update subscriptions set catalog_version = 'plans-v0'");

		MvcTestResult list = get(INSIGHTS);

		assertThat(list).hasStatus(HttpStatus.OK);
		assertThat(JsonPath.<Integer>read(body(list), "$.totalItems")).isEqualTo(4);
		assertThat(JsonPath.<Boolean>read(body(list), "$.visibility.limited")).isTrue();
		assertThat(get(INSIGHT, merchant)).hasStatus(HttpStatus.FORBIDDEN);
	}

	// ---------------------------------------------------------------------------------------------------------------

	private UUID seed(InsightDetector detector, Importance importance, int priority, String title, String subject,
					  InsightRefs refs, boolean withChange) {
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		InsightContent content = new InsightContent(title, "apoio", "assunto",
				withChange ? new ChangeLine("rotulo " + title, "valor", "detalhe") : null, null,
				new InsightEvidence(List.of(), List.of(), List.of(), "comparacao", List.of(), List.of()),
				List.of(InsightAction.primary(ActionKind.VIEW_ANALYSIS, "Ver", Map.of())), refs);
		UUID id = UUID.randomUUID();
		Insight insight = new Insight(id, UUID.fromString(workspace), "fp-" + id, InsightRules.ALGORITHM_VERSION,
				detector, "2026-11", subject, InsightStatus.ACTIVE, null, importance, 50, 50, Confidence.HIGH,
				priority, null, 5, false, content, null, null, null, null, 1, now, now, now);
		new TransactionTemplate(transactionManager).executeWithoutResult(status -> store.save(List.of(insight)));
		return id;
	}

	private MvcTestResult get(String uri, Object... ids) {
		return mvc.get().uri(uri, args(ids)).with(ana()).exchange();
	}

	private MvcTestResult post(String uri, UUID insight) {
		return mvc.post().uri(uri, workspace, insight).with(ana()).exchange();
	}

	private MvcTestResult put(String uri, UUID insight, String json) {
		return mvc.put().uri(uri, workspace, insight).with(ana()).contentType(MediaType.APPLICATION_JSON)
				.content(json).exchange();
	}

	private Object[] args(Object... ids) {
		Object[] all = new Object[ids.length + 1];
		all[0] = workspace;
		System.arraycopy(ids, 0, all, 1, ids.length);
		return all;
	}

	private static String body(MvcTestResult result) {
		try {
			return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		}
		catch (java.io.UnsupportedEncodingException e) {
			throw new IllegalStateException(e);
		}
	}

	private static RequestPostProcessor ana() {
		return jwt().jwt(t -> t.subject("sub-ana").claim("iss", ISSUER).claim("email", "ana@example.com")
				.claim("name", "Nome"));
	}

}
