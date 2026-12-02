package com.smarthealthfinance.copilot.presentation.controller;

import com.jayway.jsonpath.JsonPath;
import com.smarthealthfinance.copilot.domain.enums.AiOutcome;
import com.smarthealthfinance.copilot.domain.enums.AiRequestType;
import com.smarthealthfinance.copilot.domain.model.AiUsage;
import com.smarthealthfinance.copilot.domain.repository.AiUsageLedger;
import com.smarthealthfinance.copilot.domain.valueobject.TokenUsage;
import com.smarthealthfinance.identity.IdentityTables;
import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.support.EntitlementTestSwitches;
import com.smarthealthfinance.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.smarthealthfinance.identity.IdentityFixtures.ISSUER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/**
 * O Copilot sob os entitlements do plano (ADR-0046 §8) de ponta a ponta, com a flag de monetização ligada: Free barrado
 * antes do consentimento, limites e rate limit do Plus e do Pro, o motivo do 429, o uso com o plano e a falha do módulo
 * (Copilot fecha com 503). O histórico não consulta o plano.
 */
class CopilotEntitlementsIT extends IntegrationTest {

	private static final String WS = "/api/v1/workspaces/{id}";
	private static final String QUESTIONS = WS + "/copilot/questions";
	private static final String USAGE = WS + "/copilot/usage";
	private static final String BALANCE = "{\"question\": \"Qual é o meu saldo?\"}";

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	StringRedisTemplate redis;

	@Autowired
	AiUsageLedger ledger;

	private String workspace;

	@BeforeEach
	void setUp() throws Exception {
		IdentityTables.clean(jdbc);
		EntitlementTestSwitches.enforce(true);
		workspace = JsonPath.read(body(mvc.post().uri("/api/v1/users/me").with(ana()).exchange()), "$.workspaceId");
	}

	@Test
	void freeWorkspaceIsDeniedBeforeConsentWithTheEntitlementAndTheRequiredPlan() {
		String key = key();

		MvcTestResult denied = ask(key, BALANCE);

		assertThat(denied).hasStatus(HttpStatus.FORBIDDEN);
		String body = body(denied);
		assertThat(JsonPath.<String>read(body, "$.code")).as("o paywall vem antes do pedido de consentimento")
				.isEqualTo("ENTITLEMENT_REQUIRED");
		assertThat(JsonPath.<List<String>>read(body, "$.details[?(@.field=='entitlement')].code"))
				.containsExactly("COPILOT");
		assertThat(JsonPath.<List<String>>read(body, "$.details[?(@.field=='requiredPlan')].code"))
				.containsExactly("PLUS");
		assertThat(jdbc.queryForObject("select count(*) from ai_usage", Long.class)).isZero();
		assertThat(redis.keys("shf:copilot:idem:" + workspace + ":*")).as("a chave é liberada").isEmpty();
		assertThat(redis.keys("shf:copilot:rl:" + workspace + ":*")).as("nenhum token do balde gasto").isEmpty();
		assertThat(ask(key, BALANCE)).as("a mesma chave pode tentar de novo").hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void freeUsageShowsPlanFreeZeroLimitsAndTheRecordedUse() throws Exception {
		seedQuestions(2, 10);

		String usage = body(mvc.get().uri(USAGE, workspace).with(ana()).exchange());

		assertThat(JsonPath.<String>read(usage, "$.plan")).isEqualTo("FREE");
		assertThat(JsonPath.<Boolean>read(usage, "$.provisional")).isTrue();
		assertThat(JsonPath.<Integer>read(usage, "$.month.limit")).isZero();
		assertThat(JsonPath.<Integer>read(usage, "$.day.limit")).isZero();
		assertThat(JsonPath.<Integer>read(usage, "$.month.used")).as("o uso já registrado continua visível")
				.isEqualTo(2);
		assertThat(JsonPath.<Integer>read(usage, "$.day.used")).isEqualTo(2);
	}

	@Test
	void freeHistoryDoesNotConsultTheEntitlements() {
		assertThat(mvc.get().uri(WS + "/copilot/conversations", workspace).with(ana()).exchange())
				.hasStatus(HttpStatus.OK);
		assertThat(mvc.delete().uri(WS + "/copilot/conversations", workspace).with(ana()).exchange())
				.hasStatus(HttpStatus.NO_CONTENT);
	}

	@Test
	void trialGivesThePlusLimitsAndTheQuestionsWork() throws Exception {
		startTrial();
		grantConsent();

		assertThat(ask(key(), BALANCE)).hasStatus(HttpStatus.OK);

		String usage = body(mvc.get().uri(USAGE, workspace).with(ana()).exchange());
		assertThat(JsonPath.<String>read(usage, "$.plan")).isEqualTo("PLUS");
		assertThat(JsonPath.<Boolean>read(usage, "$.provisional")).isTrue();
		assertThat(JsonPath.<Integer>read(usage, "$.day.limit")).isEqualTo(10);
		assertThat(JsonPath.<Integer>read(usage, "$.month.limit")).isEqualTo(100);
		assertThat(JsonPath.<Integer>read(usage, "$.day.used")).isEqualTo(1);
	}

	@Test
	void expiredTrialIsFreeAgainEvenBeforeTheJobRuns() throws Exception {
		startTrial();
		grantConsent();
		jdbc.update("update subscriptions set current_period_start = current_period_start - interval '20 days', "
				+ "current_period_end = current_period_end - interval '20 days'");

		MvcTestResult denied = ask(key(), BALANCE);

		assertThat(denied).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(JsonPath.<String>read(body(denied), "$.code")).isEqualTo("ENTITLEMENT_REQUIRED");
	}

	@Test
	void plusRateLimitIsThreePerMinuteAndProIsSix() throws Exception {
		insertPro();
		grantConsent();
		for (int i = 0; i < 6; i++) {
			assertThat(ask(key(), BALANCE)).as("pergunta " + (i + 1)).hasStatus(HttpStatus.OK);
		}

		MvcTestResult limited = ask(key(), BALANCE);

		assertThat(limited).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
		assertThat(JsonPath.<String>read(body(limited), "$.code")).isEqualTo("COPILOT_RATE_LIMITED");
		assertThat(Long.parseLong(limited.getResponse().getHeader("Retry-After"))).as("recarga de 10 s no Pro")
				.isBetween(1L, 10L);

		String usage = body(mvc.get().uri(USAGE, workspace).with(ana()).exchange());
		assertThat(JsonPath.<String>read(usage, "$.plan")).isEqualTo("PRO");
		assertThat(JsonPath.<Integer>read(usage, "$.day.limit")).isEqualTo(50);
		assertThat(JsonPath.<Integer>read(usage, "$.month.limit")).isEqualTo(500);
	}

	@Test
	void plusRateLimitStopsAtThree() throws Exception {
		startTrial();
		grantConsent();
		for (int i = 0; i < 3; i++) {
			assertThat(ask(key(), BALANCE)).hasStatus(HttpStatus.OK);
		}

		MvcTestResult limited = ask(key(), BALANCE);

		assertThat(limited).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
		assertThat(Long.parseLong(limited.getResponse().getHeader("Retry-After"))).isBetween(1L, 20L);
	}

	@Test
	void dailyQuotaNamesTheWindowAndThePlan() throws Exception {
		startTrial();
		grantConsent();
		seedQuestions(10, 0);

		assertExceeded(ask(key(), BALANCE), "DAY", "PLUS");
	}

	@Test
	void monthlyQuotaNamesTheWindowAndThePlan() throws Exception {
		startTrial();
		grantConsent();
		seedQuestions(100, 0);

		assertExceeded(ask(key(), BALANCE), "MONTH", "PLUS");
	}

	@Test
	void inputTokenQuotaNamesTheWindowAndThePlan() throws Exception {
		startTrial();
		grantConsent();
		seedQuestions(1, 1_000_000);

		assertExceeded(ask(key(), BALANCE), "TOKENS", "PLUS");
	}

	@Test
	void theProPlanHasItsOwnQuota() throws Exception {
		insertPro();
		grantConsent();
		seedQuestions(10, 0);

		assertThat(ask(key(), BALANCE)).as("10 por dia é o teto do Plus, não do Pro").hasStatus(HttpStatus.OK);

		seedQuestions(40, 0);
		assertExceeded(ask(key(), BALANCE), "DAY", "PRO");
	}

	@Test
	void unavailableModuleClosesTheCopilotWith503AndReleasesTheKey() throws Exception {
		startTrial();
		grantConsent();
		EntitlementTestSwitches.failReads(true);

		MvcTestResult unavailable = ask(key(), BALANCE);

		assertThat(unavailable).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
		assertThat(JsonPath.<String>read(body(unavailable), "$.code")).isEqualTo("COPILOT_UNAVAILABLE");
		assertThat(jdbc.queryForObject("select count(*) from ai_usage", Long.class)).isZero();
		assertThat(redis.keys("shf:copilot:idem:" + workspace + ":*")).isEmpty();
		assertThat(redis.keys("shf:copilot:rl:" + workspace + ":*")).isEmpty();

		MvcTestResult usage = mvc.get().uri(USAGE, workspace).with(ana()).exchange();
		assertThat(usage).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
		assertThat(JsonPath.<String>read(body(usage), "$.code")).isEqualTo("COPILOT_UNAVAILABLE");

		EntitlementTestSwitches.failReads(false);
		assertThat(ask(key(), BALANCE)).as("o módulo volta, o Copilot volta").hasStatus(HttpStatus.OK);
	}

	@ParameterizedTest
	@EnumSource(value = EntitlementTestSwitches.RepositoryFailure.class, names = { "THROW", "SQL_ERROR" })
	void failureInsideTheRealReaderAlsoClosesTheCopilotWith503(EntitlementTestSwitches.RepositoryFailure failure)
			throws Exception {
		startTrial();
		grantConsent();
		EntitlementTestSwitches.failRepository(failure);

		MvcTestResult unavailable = ask(key(), BALANCE);

		assertThat(unavailable).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
		assertThat(JsonPath.<String>read(body(unavailable), "$.code")).isEqualTo("COPILOT_UNAVAILABLE");
		assertThat(jdbc.queryForObject("select count(*) from ai_usage", Long.class)).isZero();
		assertThat(mvc.get().uri(USAGE, workspace).with(ana()).exchange()).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);

		EntitlementTestSwitches.failRepository(EntitlementTestSwitches.RepositoryFailure.NONE);
		assertThat(ask(key(), BALANCE)).hasStatus(HttpStatus.OK);
	}

	@Test
	void subscriptionOfAnotherCatalogVersionClosesTheCopilotWith503() throws Exception {
		startTrial();
		grantConsent();
		jdbc.update("update subscriptions set catalog_version = 'plans-v0'");

		MvcTestResult unavailable = ask(key(), BALANCE);

		assertThat(unavailable).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
		assertThat(JsonPath.<String>read(body(unavailable), "$.code")).isEqualTo("COPILOT_UNAVAILABLE");
		assertThat(jdbc.queryForObject("select count(*) from ai_usage", Long.class)).isZero();
		assertThat(mvc.get().uri(USAGE, workspace).with(ana()).exchange()).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
	}

	// ---------------------------------------------------------------------------------------------------------------

	private void assertExceeded(MvcTestResult exceeded, String window, String plan) {
		assertThat(exceeded).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
		String body = body(exceeded);
		assertThat(JsonPath.<String>read(body, "$.code")).isEqualTo("COPILOT_QUOTA_EXCEEDED");
		assertThat(JsonPath.<List<String>>read(body, "$.details[?(@.field=='window')].code")).containsExactly(window);
		assertThat(JsonPath.<List<String>>read(body, "$.details[?(@.field=='plan')].code")).containsExactly(plan);
		assertThat(Instant.parse(JsonPath.read(body, "$.resetsAt"))).isAfter(Instant.now());
		assertThat(exceeded.getResponse().getHeader("Retry-After")).isNull();
	}

	/** Perguntas já registradas no ledger hoje, cada uma com {@code inputTokens} de entrada. */
	private void seedQuestions(int count, long inputTokens) {
		WorkspaceId workspaceId = new WorkspaceId(UUID.fromString(workspace));
		UserId ana = new UserId(jdbc.queryForObject("select id from users where email = 'ana@example.com'",
				UUID.class));
		for (int i = 0; i < count; i++) {
			ledger.append(new AiUsage(UUID.randomUUID(), workspaceId, ana, UUID.randomUUID(), AiRequestType.INTENT,
					"simulated", "simulated-v1", new TokenUsage(inputTokens, 0, 0, 0), BigDecimal.ZERO,
					"pricing-test", "", "", 1, AiOutcome.OK, Instant.now()));
		}
	}

	private void startTrial() {
		assertThat(mvc.post().uri(WS + "/subscription/trial", workspace).with(ana()).exchange())
				.hasStatus(HttpStatus.CREATED);
	}

	private void insertPro() {
		jdbc.update("insert into subscriptions (id, workspace_id, plan, status, origin, catalog_version, "
				+ "price_amount, current_period_start, current_period_end, created_by, created_at, updated_at) "
				+ "values (?, ?, 'PRO', 'ACTIVE', 'PROVIDER', 'plans-v1', 79.9000, now(), now() + interval '30 days', "
				+ "?, now(), now())", UUID.randomUUID(), UUID.fromString(workspace),
				jdbc.queryForObject("select id from users", UUID.class));
	}

	private void grantConsent() {
		assertThat(mvc.put().uri(WS + "/consents/COPILOT_DATA_USE", workspace).with(ana())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"granted\": true, \"termsVersion\": \"copilot-data-v2\"}")).hasStatus(HttpStatus.OK);
	}

	private MvcTestResult ask(String key, String body) {
		return mvc.post().uri(QUESTIONS, workspace).with(ana()).contentType(MediaType.APPLICATION_JSON).content(body)
				.header("Idempotency-Key", key).exchange();
	}

	private static String key() {
		return "web:" + UUID.randomUUID();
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
