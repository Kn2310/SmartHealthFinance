package com.smarthealthfinance.monetization.presentation.controller;

import com.jayway.jsonpath.JsonPath;
import com.smarthealthfinance.identity.IdentityTables;
import com.smarthealthfinance.monetization.application.usecase.ExpireSubscriptions;
import com.smarthealthfinance.support.EntitlementTestSwitches;
import com.smarthealthfinance.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.CountDownLatch;

import static com.smarthealthfinance.identity.IdentityFixtures.ISSUER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/**
 * Planos, assinatura e trial (ADR-0046 §4-§7) contra Postgres real: contrato dos endpoints, trial (criação,
 * idempotência, uso único, corrida), expiração pelo job, auditoria, eventos na outbox e os índices únicos. Roda com a
 * flag de monetização ligada (ADR-0046 §12).
 */
@ExtendWith(OutputCaptureExtension.class)
class MonetizationApiIT extends IntegrationTest {

	private static final String ME = "/api/v1/users/me";
	private static final String PLANS = "/api/v1/plans";
	private static final String SUBSCRIPTION = "/api/v1/workspaces/{workspaceId}/subscription";
	private static final String TRIAL = SUBSCRIPTION + "/trial";

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	ExpireSubscriptions expire;

	private String workspace;

	@BeforeEach
	void setUp() throws Exception {
		IdentityTables.clean(jdbc);
		EntitlementTestSwitches.enforce(true);
		workspace = read(mvc.post().uri(ME).with(ana()).exchange(), "$.workspaceId").toString();
	}

	@Test
	void plansNeedAuthenticationAndCarryTheCatalogWithoutTokenCounts() throws Exception {
		assertThat(mvc.get().uri(PLANS).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);

		MvcTestResult plans = mvc.get().uri(PLANS).with(ana()).exchange();

		assertThat(plans).hasStatus(HttpStatus.OK);
		assertThat(read(plans, "$.version")).isEqualTo("plans-v1");
		assertThat(read(plans, "$.provisional")).isEqualTo(true);
		assertThat(list(plans, "$.plans[*].plan")).containsExactly("FREE", "PLUS", "PRO");
		assertThat(list(plans, "$.plans[*].price.amount")).containsExactly("0.00", "29.90", "79.90");
		assertThat(list(plans, "$.plans[*].price.currency")).containsOnly("BRL");
		assertThat(read(plans, "$.plans[0].entitlements.copilot")).isNull();
		assertThat(read(plans, "$.plans[0].entitlements.insights.visibleLimit")).isEqualTo(3);
		assertThat(read(plans, "$.plans[0].entitlements.insights.riskAlertBonus")).isEqualTo(1);
		assertThat(read(plans, "$.plans[1].trialDays")).isEqualTo(10);
		assertThat(read(plans, "$.plans[1].entitlements.copilot.dailyQuestions")).isEqualTo(10);
		assertThat(read(plans, "$.plans[1].entitlements.copilot.monthlyQuestions")).isEqualTo(100);
		assertThat(read(plans, "$.plans[1].entitlements.copilot.ratePerMinute")).isEqualTo(3);
		assertThat(read(plans, "$.plans[2].entitlements.copilot.dailyQuestions")).isEqualTo(50);
		assertThat(read(plans, "$.plans[2].entitlements.copilot.monthlyQuestions")).isEqualTo(500);
		assertThat(read(plans, "$.plans[2].entitlements.copilot.ratePerMinute")).isEqualTo(6);
		assertThat(read(plans, "$.plans[2].entitlements.insights.full")).isEqualTo(true);
		assertThat(body(plans)).doesNotContain("monthlyInputTokens");
	}

	@Test
	void workspaceWithoutSubscriptionIsFreeAndMayStartTheTrial() throws Exception {
		MvcTestResult result = mvc.get().uri(SUBSCRIPTION, workspace).with(ana()).exchange();

		assertThat(result).hasStatus(HttpStatus.OK);
		assertThat(read(result, "$.plan")).isEqualTo("FREE");
		assertThat(read(result, "$.status")).isNull();
		assertThat(read(result, "$.currentPeriodEnd")).isNull();
		assertThat(read(result, "$.graceEndsAt")).isNull();
		assertThat(read(result, "$.cancelAtPeriodEnd")).isEqualTo(false);
		assertThat(read(result, "$.pendingPlan")).isNull();
		assertThat(read(result, "$.trial.available")).isEqualTo(true);
		assertThat(read(result, "$.trial.days")).isEqualTo(10);
		assertThat(read(result, "$.entitlements.copilot")).isNull();
		assertThat(read(result, "$.entitlements.insights.full")).isEqualTo(false);
		assertThat(read(result, "$.entitlements.insights.visibleLimit")).isEqualTo(3);
		assertThat(read(result, "$.entitlements.insights.riskAlertBonus")).isEqualTo(1);
		assertThat(read(result, "$.entitlements.openFinance")).isEqualTo(false);
		assertThat(read(result, "$.catalogVersion")).isEqualTo("plans-v1");
		assertThat(read(result, "$.provisional")).isEqualTo(true);
		assertThat(body(result)).doesNotContain("monthlyInputTokens");
		assertThat(mvc.get().uri(SUBSCRIPTION, workspace).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	@Test
	void withTheFlagOffAWorkspaceWithoutSubscriptionShowsThePlusEntitlements() throws Exception {
		EntitlementTestSwitches.enforce(false);

		MvcTestResult result = mvc.get().uri(SUBSCRIPTION, workspace).with(ana()).exchange();

		assertThat(read(result, "$.plan")).isEqualTo("PLUS");
		assertThat(read(result, "$.status")).isNull();
		assertThat(read(result, "$.entitlements.copilot.dailyQuestions")).isEqualTo(10);
		assertThat(read(result, "$.entitlements.insights.full")).isEqualTo(true);
	}

	@Test
	void startingTheTrialCreatesPlusForTenDaysWithAuditAndEvents(CapturedOutput output) throws Exception {
		Instant before = Instant.now();

		MvcTestResult created = mvc.post().uri(TRIAL, workspace).with(ana()).exchange();

		assertThat(created).hasStatus(HttpStatus.CREATED);
		assertThat(created.getResponse().getHeader(HttpHeaders.LOCATION))
				.isEqualTo("/api/v1/workspaces/" + workspace + "/subscription");
		assertThat(read(created, "$.plan")).isEqualTo("PLUS");
		assertThat(read(created, "$.status")).isEqualTo("TRIALING");
		assertThat(read(created, "$.trial.available")).isEqualTo(false);
		assertThat(read(created, "$.entitlements.copilot.dailyQuestions")).isEqualTo(10);
		assertThat(read(created, "$.entitlements.insights.full")).isEqualTo(true);
		assertThat(body(created)).doesNotContain("monthlyInputTokens");
		Instant end = Instant.parse(read(created, "$.currentPeriodEnd").toString());
		assertThat(Duration.between(before, end)).isBetween(Duration.ofDays(10).minusSeconds(5),
				Duration.ofDays(10).plusMinutes(1));

		Map<String, Object> row = jdbc.queryForMap("select * from subscriptions");
		assertThat(row).containsEntry("plan", "PLUS").containsEntry("status", "TRIALING")
				.containsEntry("origin", "TRIAL").containsEntry("catalog_version", "plans-v1")
				.containsEntry("cancel_at_period_end", false);
		assertThat(row.get("price_amount")).isNull();
		assertThat(row.get("grace_ends_at")).isNull();
		assertThat(row.get("pending_plan")).isNull();
		assertThat(row.get("ended_at")).isNull();
		assertThat(row.get("workspace_id")).isEqualTo(UUID.fromString(workspace));
		assertThat(row.get("created_by")).isEqualTo(jdbc.queryForObject("select id from users", UUID.class));

		Map<String, Object> audit = jdbc.queryForMap("select * from subscription_audit");
		assertThat(audit).containsEntry("cause", "TRIAL_STARTED").containsEntry("to_status", "TRIALING")
				.containsEntry("plan", "PLUS");
		assertThat(audit.get("from_status")).isNull();
		assertThat(audit.get("actor_user_id")).isEqualTo(row.get("created_by"));
		assertThat(audit.get("subscription_id")).isEqualTo(row.get("id"));

		Map<String, Object> changed = event("subscription.changed");
		assertThat(changed).containsEntry("subscriptionId", row.get("id").toString())
				.containsEntry("plan", "PLUS").containsEntry("status", "TRIALING")
				.containsEntry("cause", "TRIAL_STARTED").containsEntry("catalogVersion", "plans-v1")
				.doesNotContainKey("previousStatus");
		Map<String, Object> entitlements = event("entitlements.changed");
		assertThat(entitlements).containsEntry("plan", "PLUS").containsEntry("catalogVersion", "plans-v1")
				.containsKey("effectiveAt");
		assertThat(changed.keySet()).containsExactlyInAnyOrder("subscriptionId", "plan", "status", "cause",
				"catalogVersion");
		assertThat(entitlements.keySet()).containsExactlyInAnyOrder("plan", "catalogVersion", "effectiveAt");

		MvcTestResult read = mvc.get().uri(SUBSCRIPTION, workspace).with(ana()).exchange();
		assertThat(read(read, "$.status")).isEqualTo("TRIALING");
		assertThat(read(read, "$.trial.available")).isEqualTo(false);
		assertThat(output.getAll()).doesNotContain("ana@example.com");
	}

	@Test
	void startingTheTrialAgainWhileItRunsIsIdempotent() throws Exception {
		MvcTestResult first = mvc.post().uri(TRIAL, workspace).with(ana()).exchange();
		MvcTestResult again = mvc.post().uri(TRIAL, workspace).with(ana()).exchange();

		assertThat(first).hasStatus(HttpStatus.CREATED);
		assertThat(again).hasStatus(HttpStatus.OK);
		assertThat(read(again, "$.status")).isEqualTo("TRIALING");
		assertThat(read(again, "$.currentPeriodEnd")).isEqualTo(read(first, "$.currentPeriodEnd"));
		assertThat(count("subscriptions")).isEqualTo(1);
		assertThat(count("subscription_audit")).isEqualTo(1);
		assertThat(eventCount("subscription.changed")).isEqualTo(1);
		assertThat(eventCount("entitlements.changed")).isEqualTo(1);
	}

	@Test
	void anUsedTrialIsNotAvailableAgain() throws Exception {
		mvc.post().uri(TRIAL, workspace).with(ana()).exchange();
		makeDue();
		assertThat(expire.execute()).isEqualTo(1);

		MvcTestResult again = mvc.post().uri(TRIAL, workspace).with(ana()).exchange();

		assertThat(again).hasStatus(HttpStatus.CONFLICT);
		assertThat(read(again, "$.code")).isEqualTo("TRIAL_NOT_AVAILABLE");
		MvcTestResult view = mvc.get().uri(SUBSCRIPTION, workspace).with(ana()).exchange();
		assertThat(read(view, "$.plan")).isEqualTo("FREE");
		assertThat(read(view, "$.status")).isNull();
		assertThat(read(view, "$.trial.available")).as("o trial é um por Workspace, para sempre").isEqualTo(false);
		assertThat(count("subscriptions")).isEqualTo(1);
	}

	@Test
	void aTrialThatPassedItsDateIsNotRestartedBeforeTheJobRuns() throws Exception {
		mvc.post().uri(TRIAL, workspace).with(ana()).exchange();
		makeDue();

		MvcTestResult view = mvc.get().uri(SUBSCRIPTION, workspace).with(ana()).exchange();
		MvcTestResult again = mvc.post().uri(TRIAL, workspace).with(ana()).exchange();

		assertThat(read(view, "$.plan")).as("resolvido pelas datas, antes do job").isEqualTo("FREE");
		assertThat(read(view, "$.status")).isNull();
		assertThat(read(view, "$.currentPeriodEnd")).isNull();
		assertThat(read(view, "$.entitlements.copilot")).isNull();
		assertThat(again).hasStatus(HttpStatus.CONFLICT);
	}

	@Test
	void anotherActiveSubscriptionBlocksTheTrial() throws Exception {
		insert("PROVIDER", "ACTIVE", "PRO", "now() - interval '1 day'", "now() + interval '29 days'", "null");

		MvcTestResult result = mvc.post().uri(TRIAL, workspace).with(ana()).exchange();

		assertThat(result).hasStatus(HttpStatus.CONFLICT);
		assertThat(read(result, "$.code")).isEqualTo("TRIAL_NOT_AVAILABLE");
		MvcTestResult view = mvc.get().uri(SUBSCRIPTION, workspace).with(ana()).exchange();
		assertThat(read(view, "$.plan")).isEqualTo("PRO");
		assertThat(read(view, "$.status")).isEqualTo("ACTIVE");
		assertThat(read(view, "$.entitlements.copilot.dailyQuestions")).isEqualTo(50);
		assertThat(read(view, "$.trial.available")).isEqualTo(false);
		assertThat(count("subscription_audit")).isZero();
	}

	@Test
	void simultaneousTrialRequestsCreateExactlyOne() throws Exception {
		int requests = 6;
		ExecutorService pool = Executors.newFixedThreadPool(requests);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<Future<Integer>> futures = new ArrayList<>();
			for (int i = 0; i < requests; i++) {
				Callable<Integer> call = () -> {
					start.await();
					return mvc.post().uri(TRIAL, workspace).with(ana()).exchange().getResponse().getStatus();
				};
				futures.add(pool.submit(call));
			}
			start.countDown();
			List<Integer> statuses = new ArrayList<>();
			for (Future<Integer> future : futures) {
				statuses.add(future.get());
			}

			assertThat(statuses).containsOnly(201, 200).filteredOn(status -> status == 201).hasSize(1);
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(count("subscriptions")).isEqualTo(1);
		assertThat(count("subscription_audit")).isEqualTo(1);
		assertThat(eventCount("subscription.changed")).isEqualTo(1);
		assertThat(eventCount("entitlements.changed")).isEqualTo(1);
	}

	@Test
	void expiryJobEndsTrialCanceledAndPastDueAfterTheirDatesAndIsIdempotent() throws Exception {
		mvc.post().uri(TRIAL, workspace).with(ana()).exchange();
		makeDue();
		UUID id = jdbc.queryForObject("select id from subscriptions", UUID.class);

		assertThat(expire.execute()).isEqualTo(1);

		Map<String, Object> row = jdbc.queryForMap("select * from subscriptions");
		assertThat(row).containsEntry("status", "EXPIRED");
		assertThat(row.get("ended_at")).isNotNull();
		assertThat(jdbc.queryForList("select cause, from_status, to_status, actor_user_id from subscription_audit "
				+ "order by occurred_at, id")).hasSize(2).last().satisfies(audit -> {
					assertThat(audit).containsEntry("cause", "PERIOD_ENDED").containsEntry("from_status", "TRIALING")
							.containsEntry("to_status", "EXPIRED");
					assertThat(audit.get("actor_user_id")).as("o job não tem autor").isNull();
				});
		List<Map<String, Object>> changes = events("subscription.changed");
		assertThat(changes).hasSize(2);
		Map<String, Object> expired = changes.stream().filter(e -> "EXPIRED".equals(e.get("status"))).findFirst()
				.orElseThrow();
		assertThat(expired).containsEntry("previousStatus", "TRIALING").containsEntry("cause", "PERIOD_ENDED")
				.containsEntry("subscriptionId", id.toString());
		assertThat(events("entitlements.changed")).extracting(e -> e.get("plan")).containsExactlyInAnyOrder("PLUS",
				"FREE");

		assertThat(expire.execute()).as("idempotente").isZero();
		assertThat(count("subscription_audit")).isEqualTo(2);
		assertThat(eventCount("subscription.changed")).isEqualTo(2);
	}

	@Test
	void expiryJobUsesTheGraceEndForPastDueAndLeavesRunningOnesAlone() throws Exception {
		insert("PROVIDER", "PAST_DUE", "PRO", "now() - interval '40 days'", "now() - interval '10 days'",
				"now() - interval '1 hour'");

		assertThat(expire.execute()).isEqualTo(1);

		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("EXPIRED");
		assertThat(jdbc.queryForObject("select cause from subscription_audit", String.class))
				.isEqualTo("GRACE_ENDED");
		assertThat(jdbc.queryForObject("select from_status from subscription_audit", String.class))
				.isEqualTo("PAST_DUE");

		insert("PROVIDER", "PAST_DUE", "PLUS", "now() - interval '40 days'", "now() - interval '10 days'",
				"now() + interval '3 days'");
		assertThat(expire.execute()).as("carência ainda vale, mesmo com o ciclo vencido").isZero();
		assertThat(jdbc.queryForObject("select status from subscriptions where status <> 'EXPIRED'",
				String.class)).isEqualTo("PAST_DUE");
	}

	@Test
	void expiryJobEndsACanceledSubscriptionAtTheEndOfTheCycle() throws Exception {
		insert("PROVIDER", "CANCELED", "PLUS", "now() - interval '31 days'", "now() - interval '1 day'", "null");

		assertThat(expire.execute()).isEqualTo(1);

		assertThat(jdbc.queryForObject("select cause from subscription_audit", String.class))
				.isEqualTo("PERIOD_ENDED");
	}

	@Test
	void activeSubscriptionsNeverExpireByTheJob() throws Exception {
		insert("PROVIDER", "ACTIVE", "PLUS", "now() - interval '90 days'", "now() - interval '60 days'", "null");

		assertThat(expire.execute()).isZero();
		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("ACTIVE");
	}

	@Test
	void onlyOneCurrentSubscriptionAndOneTrialPerWorkspaceAreAllowedByTheDatabase() throws Exception {
		mvc.post().uri(TRIAL, workspace).with(ana()).exchange();

		assertThatThrownBy(() -> insert("PROVIDER", "ACTIVE", "PRO", "now()", "now() + interval '30 days'", "null"))
				.as("duas vigentes").isInstanceOf(DataIntegrityViolationException.class);

		makeDue();
		expire.execute();
		assertThatThrownBy(() -> insert("TRIAL", "TRIALING", "PLUS", "now()", "now() + interval '10 days'", "null"))
				.as("segundo trial, mesmo com o primeiro expirado")
				.isInstanceOf(DataIntegrityViolationException.class);
		insert("PROVIDER", "ACTIVE", "PRO", "now()", "now() + interval '30 days'", "null");
		assertThat(count("subscriptions")).as("depois de expirada, uma nova assinatura cria outra linha")
				.isEqualTo(2);
	}

	@Test
	void theDatabaseMirrorsTheDomainInvariants() {
		assertThatThrownBy(() -> insert("PROVIDER", "ACTIVE", "FREE", "now()", "now() + interval '30 days'", "null"))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> insert("PROVIDER", "PAST_DUE", "PLUS", "now()", "now() + interval '30 days'", "null"))
				.as("PAST_DUE exige carência").isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> insert("PROVIDER", "ACTIVE", "PLUS", "now()", "now() - interval '1 day'", "null"))
				.as("fim depois do início").isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> insert("PROVIDER", "ACTIVE", "PLUS", "now()", "now() + interval '30 days'",
				"now() + interval '1 day'")).as("carência só em PAST_DUE")
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(count("subscriptions")).isZero();
	}

	@Test
	void theAuditTrailIsAppendOnly() throws Exception {
		mvc.post().uri(TRIAL, workspace).with(ana()).exchange();

		assertThatThrownBy(() -> jdbc.update("update subscription_audit set cause = 'SUPPORT'"))
				.isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
		assertThat(jdbc.queryForObject("select cause from subscription_audit", String.class))
				.isEqualTo("TRIAL_STARTED");
	}

	// ---------------------------------------------------------------------------------------------------------------

	/** Vence o prazo do único trial: o ciclo inteiro recua 20 dias (fim há 10). */
	private void makeDue() {
		jdbc.update("update subscriptions set current_period_start = current_period_start - interval '20 days', "
				+ "current_period_end = current_period_end - interval '20 days'");
	}

	private void insert(String origin, String status, String plan, String start, String end, String grace) {
		jdbc.update("insert into subscriptions (id, workspace_id, plan, status, origin, catalog_version, "
				+ "price_amount, current_period_start, current_period_end, grace_ends_at, ended_at, created_by, "
				+ "created_at, updated_at) values (?, ?, ?, ?, ?, 'plans-v1', 29.9000, " + start + ", " + end + ", "
				+ grace + ", " + ("EXPIRED".equals(status) ? "now()" : "null") + ", ?, now(), now())",
				UUID.randomUUID(), UUID.fromString(workspace), plan, status, origin,
				jdbc.queryForObject("select id from users", UUID.class));
	}

	private int count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Integer.class);
	}

	private int eventCount(String type) {
		return jdbc.queryForObject("select count(*) from outbox_events where event_type = ?", Integer.class, type);
	}

	private List<Map<String, Object>> events(String type) {
		return jdbc.queryForList("select payload::text from outbox_events where event_type = ? order by occurred_at, id",
				type).stream().map(row -> (Map<String, Object>) JsonPath.read(row.get("payload").toString(), "$"))
				.toList();
	}

	private Map<String, Object> event(String type) {
		List<Map<String, Object>> found = events(type);
		assertThat(found).hasSize(1);
		return found.get(0);
	}

	private static RequestPostProcessor ana() {
		return jwt().jwt(token -> token.subject("sub-ana").claim("iss", ISSUER).claim("email", "ana@example.com")
				.claim("name", "Nome"));
	}

	private static String body(MvcTestResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static Object read(MvcTestResult result, String path) throws Exception {
		return JsonPath.read(body(result), path);
	}

	private static List<String> list(MvcTestResult result, String path) throws Exception {
		return JsonPath.read(body(result), path);
	}

}
