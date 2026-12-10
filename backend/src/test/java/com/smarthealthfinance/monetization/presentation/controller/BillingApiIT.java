package com.smarthealthfinance.monetization.presentation.controller;

import com.jayway.jsonpath.JsonPath;
import com.smarthealthfinance.identity.IdentityTables;
import com.smarthealthfinance.monetization.application.usecase.ExpireSubscriptions;
import com.smarthealthfinance.monetization.application.usecase.ProcessBillingWebhooks;
import com.smarthealthfinance.monetization.application.usecase.PurgeBillingWebhookEvents;
import com.smarthealthfinance.monetization.application.usecase.ReconcileSubscriptions;
import com.smarthealthfinance.monetization.infrastructure.billing.simulated.SimulatedBillingProvider;
import com.smarthealthfinance.monetization.infrastructure.billing.simulated.SimulatedBillingProvider.SignedEvent;
import com.smarthealthfinance.support.EntitlementTestSwitches;
import com.smarthealthfinance.support.IntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.smarthealthfinance.identity.IdentityFixtures.ISSUER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/**
 * Checkout, troca de plano, cancelamento, webhooks e reconciliação (ADR-0047) com o provedor simulado e Postgres real:
 * contrato dos endpoints, estados, auditoria com o evento de origem, eventos na outbox, idempotência, ordem dos eventos,
 * isolamento por Workspace e falha do provedor. Os jobs ficam desligados no perfil de teste: os casos de uso são
 * chamados direto, para a ordem ser determinística.
 */
@ExtendWith(OutputCaptureExtension.class)
class BillingApiIT extends IntegrationTest {

	private static final String ME = "/api/v1/users/me";
	private static final String WORKSPACE_SCOPE = "/api/v1/workspaces/{workspaceId}";
	private static final String CHECKOUT = WORKSPACE_SCOPE + "/billing/checkout";
	private static final String CONFIRM = CHECKOUT + "/{sessionId}/confirm";
	private static final String PAYMENT_METHOD = WORKSPACE_SCOPE + "/billing/payment-method";
	private static final String SUBSCRIPTION = WORKSPACE_SCOPE + "/subscription";
	private static final String WEBHOOK = "/webhooks/billing/stripe";

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	SimulatedBillingProvider simulated;

	@Autowired
	ProcessBillingWebhooks processWebhooks;

	@Autowired
	ReconcileSubscriptions reconcile;

	@Autowired
	ExpireSubscriptions expire;

	@Autowired
	PurgeBillingWebhookEvents purge;

	@Autowired
	MeterRegistry meters;

	@Autowired
	com.smarthealthfinance.monetization.domain.repository.BillingWebhookEvents webhookEvents;

	@Autowired
	com.smarthealthfinance.identity.application.service.WorkspaceAccessGuard accessGuard;

	@Autowired
	com.smarthealthfinance.monetization.application.service.BillingWebhookQueue queue;

	private String workspace;

	@BeforeEach
	void setUp() throws Exception {
		IdentityTables.clean(jdbc);
		EntitlementTestSwitches.enforce(true);
		simulated.reset();
		workspace = read(mvc.post().uri(ME).with(ana()).exchange(), "$.workspaceId").toString();
	}

	// --- checkout e confirmação ------------------------------------------------------------------------------------

	@Test
	void checkoutThenConfirmCreatesTheSubscriptionAndConfirmIsIdempotent() throws Exception {
		MvcTestResult started = checkout(workspace, "PLUS");

		assertThat(started).hasStatus(HttpStatus.CREATED);
		assertThat((String) read(started, "$.url")).startsWith("https://billing.simulated.invalid/checkout/");
		assertThat(read(started, "$.expiresAt")).isNotNull();
		String session = sessionOf(started);
		assertThat(count("billing_customers")).isEqualTo(1);
		assertThat(count("subscriptions")).as("o checkout sozinho não cria assinatura").isZero();

		MvcTestResult unpaid = confirm(workspace, session);
		assertThat(unpaid).hasStatus(HttpStatus.ACCEPTED);
		assertThat(read(unpaid, "$.plan")).isEqualTo("FREE");

		simulated.payCheckout(session);
		MvcTestResult confirmed = confirm(workspace, session);

		assertThat(confirmed).hasStatus(HttpStatus.OK);
		assertThat(read(confirmed, "$.plan")).isEqualTo("PLUS");
		assertThat(read(confirmed, "$.status")).isEqualTo("ACTIVE");
		Map<String, Object> row = jdbc.queryForMap("select * from subscriptions");
		assertThat(row).containsEntry("origin", "PROVIDER").containsEntry("provider", "SIMULATED")
				.containsEntry("status", "ACTIVE").containsEntry("plan", "PLUS");
		assertThat((java.math.BigDecimal) row.get("price_amount")).isEqualByComparingTo("29.90");
		assertThat((String) row.get("provider_subscription_id")).isNotBlank();
		assertThat((String) row.get("provider_customer_id")).isEqualTo(
				jdbc.queryForObject("select customer_id from billing_customers", String.class));
		assertThat(jdbc.queryForObject("select cause from subscription_audit", String.class))
				.isEqualTo("CHECKOUT_COMPLETED");
		assertThat(jdbc.queryForObject("select provider_event_id from subscription_audit", String.class)).isNull();
		assertThat(event("subscription.changed")).containsEntry("cause", "CHECKOUT_COMPLETED")
				.containsEntry("status", "ACTIVE").doesNotContainKey("previousStatus");
		assertThat(event("entitlements.changed")).containsEntry("plan", "PLUS");

		assertThat(confirm(workspace, session)).hasStatus(HttpStatus.OK);
		assertThat(count("subscriptions")).isEqualTo(1);
		assertThat(count("subscription_audit")).as("confirmar de novo não audita").isEqualTo(1);
		assertThat(eventCount("subscription.changed")).isEqualTo(1);
	}

	@Test
	void checkoutWithAPaidSubscriptionIsRefusedAndTheFreePlanCannotBeBought() throws Exception {
		subscribe("PLUS");

		MvcTestResult again = checkout(workspace, "PRO");

		assertThat(again).hasStatus(HttpStatus.CONFLICT);
		assertThat(read(again, "$.code")).isEqualTo("SUBSCRIPTION_ACTIVE");
		assertThat(checkout(workspace, "FREE")).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(checkout(workspace, "DIAMANTE")).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(mvc.post().uri(CHECKOUT, workspace).with(ana()).contentType(MediaType.APPLICATION_JSON)
				.content("{}").exchange()).hasStatus(HttpStatus.BAD_REQUEST);
	}

	@Test
	void theIdempotencyKeyIsValidatedAndTheRoutesNeedAuthentication() throws Exception {
		assertThat(mvc.post().uri(CHECKOUT, workspace).with(ana()).header("Idempotency-Key", "chave com espaço")
				.contentType(MediaType.APPLICATION_JSON).content("{\"plan\":\"PLUS\"}").exchange())
				.hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(mvc.post().uri(CHECKOUT, workspace).with(ana()).header("Idempotency-Key", "web:checkout-1")
				.contentType(MediaType.APPLICATION_JSON).content("{\"plan\":\"PLUS\"}").exchange())
				.hasStatus(HttpStatus.CREATED);

		assertThat(mvc.post().uri(CHECKOUT, workspace).contentType(MediaType.APPLICATION_JSON)
				.content("{\"plan\":\"PLUS\"}").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(mvc.post().uri(SUBSCRIPTION + "/cancel", workspace).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(mvc.post().uri(PAYMENT_METHOD, workspace).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	@Test
	void subscribingDuringTheTrialConvertsItAndTheFirstInvoiceActivates() throws Exception {
		assertThat(mvc.post().uri(SUBSCRIPTION + "/trial", workspace).with(ana()).exchange())
				.hasStatus(HttpStatus.CREATED);
		Instant trialEnd = jdbc.queryForObject("select current_period_end from subscriptions", java.sql.Timestamp.class)
				.toInstant();

		String session = sessionOf(checkout(workspace, "PRO"));
		String ref = simulated.payCheckout(session);
		assertThat(simulated.current(ref).trialEnd()).as("a cobrança começa no fim do trial").isEqualTo(trialEnd);

		MvcTestResult confirmed = confirm(workspace, session);

		assertThat(confirmed).hasStatus(HttpStatus.OK);
		assertThat(read(confirmed, "$.plan")).isEqualTo("PRO");
		assertThat(read(confirmed, "$.status")).isEqualTo("TRIALING");
		List<Map<String, Object>> rows = jdbc.queryForList(
				"select origin, status, plan, current_period_end from subscriptions order by created_at, id");
		assertThat(rows).hasSize(2);
		assertThat(rows.get(0)).containsEntry("origin", "TRIAL").containsEntry("status", "EXPIRED");
		assertThat(rows.get(1)).containsEntry("origin", "PROVIDER").containsEntry("status", "TRIALING")
				.containsEntry("plan", "PRO");
		assertThat(((java.sql.Timestamp) rows.get(1).get("current_period_end")).toInstant()).isEqualTo(trialEnd);
		// As duas últimas nascem na mesma transação e no mesmo instante: a ordem entre elas não é garantida.
		assertThat(causes()).hasSize(3).first().isEqualTo("TRIAL_STARTED");
		assertThat(causes()).containsExactlyInAnyOrder("TRIAL_STARTED", "TRIAL_CONVERTED", "CHECKOUT_COMPLETED");
		assertThat(events("subscription.changed")).extracting(e -> e.get("cause"))
				.containsExactlyInAnyOrder("TRIAL_STARTED", "TRIAL_CONVERTED", "CHECKOUT_COMPLETED");
		assertThat(events("entitlements.changed")).extracting(e -> e.get("plan")).containsExactly("PLUS", "PRO");

		simulated.firstInvoicePaid(ref);
		assertThat(webhook("invoice.paid", ref)).hasStatus(HttpStatus.OK);
		assertThat(processWebhooks.execute()).isEqualTo(1);

		assertThat(jdbc.queryForObject("select status from subscriptions where origin = 'PROVIDER'", String.class))
				.isEqualTo("ACTIVE");
		assertThat(jdbc.queryForObject("select cause from subscription_audit order by occurred_at desc, id desc limit 1",
				String.class)).isEqualTo("PROVIDER");
	}

	@Test
	void subscribingWithLessThanTheProviderMinimumOfTrialLeftChargesRightAway() throws Exception {
		mvc.post().uri(SUBSCRIPTION + "/trial", workspace).with(ana()).exchange();
		jdbc.update("update subscriptions set current_period_end = now() + interval '1 day'");

		String session = sessionOf(checkout(workspace, "PLUS"));
		String ref = simulated.payCheckout(session);

		assertThat(simulated.current(ref).trialEnd()).isNull();
		assertThat(confirm(workspace, session)).hasStatus(HttpStatus.OK);
		assertThat(jdbc.queryForObject("select status from subscriptions where origin = 'PROVIDER'", String.class))
				.isEqualTo("ACTIVE");
		assertThat(jdbc.queryForObject("select status from subscriptions where origin = 'TRIAL'", String.class))
				.isEqualTo("EXPIRED");
	}

	// --- troca de plano, cancelamento e retomada -----------------------------------------------------------------

	@Test
	void upgradeIsImmediateAndIdempotent() throws Exception {
		subscribe("PLUS");

		MvcTestResult upgraded = changePlan(workspace, "PRO");

		assertThat(upgraded).hasStatus(HttpStatus.OK);
		assertThat(read(upgraded, "$.plan")).isEqualTo("PRO");
		assertThat(read(upgraded, "$.pendingPlan")).isNull();
		assertThat(jdbc.queryForObject("select price_amount from subscriptions", java.math.BigDecimal.class))
				.isEqualByComparingTo("79.90");
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED", "PLAN_CHANGED");
		assertThat(events("entitlements.changed")).extracting(e -> e.get("plan")).containsExactly("PLUS", "PRO");

		assertThat(changePlan(workspace, "PRO")).hasStatus(HttpStatus.OK);
		assertThat(causes()).as("repetir o plano não muda nada").hasSize(2);
	}

	@Test
	void downgradeIsScheduledForTheEndOfTheCycleAndAppliedOnRenewal() throws Exception {
		String ref = subscribe("PRO");

		MvcTestResult scheduled = changePlan(workspace, "PLUS");

		assertThat(scheduled).hasStatus(HttpStatus.OK);
		assertThat(read(scheduled, "$.plan")).isEqualTo("PRO");
		assertThat(read(scheduled, "$.pendingPlan")).isEqualTo("PLUS");
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED", "DOWNGRADE_SCHEDULED");
		assertThat(eventCount("entitlements.changed")).as("o plano efetivo não mudou").isEqualTo(1);
		assertThat(changePlan(workspace, "PLUS")).as("idempotente").hasStatus(HttpStatus.OK);
		assertThat(causes()).hasSize(2);

		simulated.renew(ref);
		assertThat(webhook("customer.subscription.updated", ref)).hasStatus(HttpStatus.OK);
		processWebhooks.execute();

		Map<String, Object> row = jdbc.queryForMap("select plan, pending_plan, price_amount from subscriptions");
		assertThat(row).containsEntry("plan", "PLUS").containsEntry("pending_plan", null);
		assertThat((java.math.BigDecimal) row.get("price_amount")).isEqualByComparingTo("29.90");
		assertThat(causes().get(2)).isEqualTo("PLAN_CHANGED");
		assertThat(events("entitlements.changed")).extracting(e -> e.get("plan")).containsExactly("PRO", "PLUS");
	}

	@Test
	void cancelAndResumeAreIdempotentAndResumeStopsAtTheEndOfTheCycle() throws Exception {
		subscribe("PLUS");

		MvcTestResult canceled = post(SUBSCRIPTION + "/cancel", workspace);

		assertThat(canceled).hasStatus(HttpStatus.OK);
		assertThat(read(canceled, "$.status")).isEqualTo("CANCELED");
		assertThat(read(canceled, "$.cancelAtPeriodEnd")).isEqualTo(true);
		assertThat(read(canceled, "$.plan")).as("o direito vale até o fim do ciclo").isEqualTo("PLUS");
		assertThat(post(SUBSCRIPTION + "/cancel", workspace)).hasStatus(HttpStatus.OK);
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED", "CANCEL_REQUESTED");

		MvcTestResult resumed = post(SUBSCRIPTION + "/resume", workspace);
		assertThat(resumed).hasStatus(HttpStatus.OK);
		assertThat(read(resumed, "$.status")).isEqualTo("ACTIVE");
		assertThat(read(resumed, "$.cancelAtPeriodEnd")).isEqualTo(false);
		assertThat(post(SUBSCRIPTION + "/resume", workspace)).hasStatus(HttpStatus.OK);
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED", "CANCEL_REQUESTED", "RESUMED");

		post(SUBSCRIPTION + "/cancel", workspace);
		jdbc.update("update subscriptions set current_period_start = current_period_start - interval '40 days', "
				+ "current_period_end = now() - interval '1 day'");
		MvcTestResult tooLate = post(SUBSCRIPTION + "/resume", workspace);
		assertThat(tooLate).hasStatus(HttpStatus.CONFLICT);
		assertThat(read(tooLate, "$.code")).isEqualTo("SUBSCRIPTION_NOT_ACTIVE");
	}

	@Test
	void billingActionsWithoutAPaidSubscriptionAreConflicts() throws Exception {
		for (MvcTestResult result : List.of(changePlan(workspace, "PRO"), post(SUBSCRIPTION + "/cancel", workspace),
				post(SUBSCRIPTION + "/resume", workspace), post(PAYMENT_METHOD, workspace))) {
			assertThat(result).hasStatus(HttpStatus.CONFLICT);
			assertThat(read(result, "$.code")).isEqualTo("SUBSCRIPTION_NOT_ACTIVE");
		}
		mvc.post().uri(SUBSCRIPTION + "/trial", workspace).with(ana()).exchange();
		assertThat(changePlan(workspace, "PRO")).as("o trial não troca de plano").hasStatus(HttpStatus.CONFLICT);
		assertThat(count("subscription_audit")).isEqualTo(1);
	}

	@Test
	void thePaymentMethodSessionReturnsAHostedUrlOnlyAfterACustomerExists() throws Exception {
		subscribe("PLUS");

		MvcTestResult session = post(PAYMENT_METHOD, workspace);

		assertThat(session).hasStatus(HttpStatus.OK);
		assertThat((String) read(session, "$.url")).startsWith("https://billing.simulated.invalid/portal/");
	}

	// --- falha de cobrança, carência e recuperação ---------------------------------------------------------------

	@Test
	void aFailedChargeOpensGraceAndRecoveryClosesIt() throws Exception {
		String ref = subscribe("PLUS");

		simulated.failPayment(ref);
		SignedEvent failed = signedEvent("invoice.payment_failed", ref);
		assertThat(post(failed)).hasStatus(HttpStatus.OK);
		assertThat(jdbc.queryForObject("select status from billing_webhook_events", String.class)).isEqualTo("PENDING");
		assertThat(processWebhooks.execute()).isEqualTo(1);

		Map<String, Object> row = jdbc.queryForMap("select status, grace_ends_at from subscriptions");
		assertThat(row).containsEntry("status", "PAST_DUE");
		Instant grace = ((java.sql.Timestamp) row.get("grace_ends_at")).toInstant();
		assertThat(grace).isBetween(Instant.now().plus(Duration.ofDays(7)).minusSeconds(60),
				Instant.now().plus(Duration.ofDays(7)).plusSeconds(60));
		assertThat(jdbc.queryForObject("select provider_event_id from subscription_audit where cause = 'PAYMENT_FAILED'",
				String.class)).isEqualTo(failed.eventId());
		assertThat(event("subscription.changed", "PAYMENT_FAILED")).containsEntry("previousStatus", "ACTIVE")
				.containsEntry("status", "PAST_DUE");
		assertThat(jdbc.queryForObject("select status from billing_webhook_events", String.class))
				.isEqualTo("PROCESSED");

		simulated.recoverPayment(ref);
		post(signedEvent("invoice.paid", ref));
		processWebhooks.execute();

		assertThat(jdbc.queryForMap("select status, grace_ends_at from subscriptions")).containsEntry("status", "ACTIVE")
				.containsEntry("grace_ends_at", null);
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED", "PAYMENT_FAILED", "PAYMENT_RECOVERED");
	}

	@Test
	void graceEndingExpiresTheSubscriptionByTheJobEvenWithoutAWebhook() throws Exception {
		String ref = subscribe("PRO");
		simulated.failPayment(ref);
		post(signedEvent("invoice.payment_failed", ref));
		processWebhooks.execute();
		jdbc.update("update subscriptions set grace_ends_at = now() - interval '1 minute'");

		assertThat(expire.execute()).isEqualTo(1);

		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("EXPIRED");
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED", "PAYMENT_FAILED", "GRACE_ENDED");
		MvcTestResult view = mvc.get().uri(SUBSCRIPTION, workspace).with(ana()).exchange();
		assertThat(read(view, "$.plan")).isEqualTo("FREE");
		assertThat(events("entitlements.changed")).extracting(e -> e.get("plan")).containsExactly("PRO", "FREE");

		simulated.recoverPayment(ref);
		post(signedEvent("invoice.paid", ref));
		processWebhooks.execute();
		assertThat(jdbc.queryForObject("select status from subscriptions", String.class))
				.as("EXPIRED é terminal: um webhook tardio não revive").isEqualTo("EXPIRED");
	}

	@Test
	void theProviderEndingTheSubscriptionExpiresItBeforeTheLocalDeadline() throws Exception {
		String ref = subscribe("PLUS");
		post(SUBSCRIPTION + "/cancel", workspace);

		simulated.endSubscription(ref);
		post(signedEvent("customer.subscription.deleted", ref));
		processWebhooks.execute();

		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("EXPIRED");
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED", "CANCEL_REQUESTED", "PROVIDER");
	}

	// --- webhook: assinatura, replay, ordem, retentativa --------------------------------------------------------

	@Test
	void anInvalidSignatureIsRefusedWithAMetricAndNoBodyInTheLog(CapturedOutput output) throws Exception {
		SignedEvent event = signedEvent("customer.subscription.updated", "sub_secret_marker_ref");
		double before = meters.counter("shf.billing.webhook.invalid_signature").count();

		MvcTestResult noHeader = mvc.post().uri(WEBHOOK).contentType(MediaType.APPLICATION_JSON).content(event.body())
				.exchange();
		MvcTestResult wrong = webhookRaw(event.body(), "t=" + Instant.now().getEpochSecond() + ",v1=deadbeef");
		MvcTestResult tampered = webhookRaw(new String(event.body(), StandardCharsets.UTF_8)
				.replace("customer.subscription.updated", "customer.subscription.deleted")
				.getBytes(StandardCharsets.UTF_8), event.signature());
		SignedEvent stale = simulated.signedEvent("evt_stale", "customer.subscription.updated", "sub_x", false,
				Instant.now().minus(Duration.ofMinutes(10)));
		MvcTestResult tooOld = webhookRaw(stale.body(), stale.signature());

		for (MvcTestResult result : List.of(noHeader, wrong, tampered, tooOld)) {
			assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		}
		assertThat(meters.counter("shf.billing.webhook.invalid_signature").count() - before).isEqualTo(4.0);
		assertThat(count("billing_webhook_events")).isZero();
		assertThat(output.getAll()).doesNotContain("sub_secret_marker_ref").doesNotContain(event.eventId());
	}

	@Test
	void livemodeEventsAreRejectedAndCounted() throws Exception {
		double before = meters.counter("shf.billing.webhook.livemode_rejected").count();
		SignedEvent live = simulated.signedEvent("evt_live_1", "invoice.paid", "sub_x", true, Instant.now());

		assertThat(webhookRaw(live.body(), live.signature())).hasStatus(HttpStatus.BAD_REQUEST);

		assertThat(meters.counter("shf.billing.webhook.livemode_rejected").count() - before).isEqualTo(1.0);
		assertThat(count("billing_webhook_events")).isZero();
	}

	@Test
	void aRepeatedEventIsStoredOnceAndAnswersOkAndTheBodyIsNotLogged(CapturedOutput output) throws Exception {
		String ref = subscribe("PLUS");
		SignedEvent event = signedEvent("customer.subscription.updated", ref);

		assertThat(post(event)).hasStatus(HttpStatus.OK);
		assertThat(post(event)).hasStatus(HttpStatus.OK);

		assertThat(count("billing_webhook_events")).isEqualTo(1);
		processWebhooks.execute();
		assertThat(post(event)).as("repetido depois de processado").hasStatus(HttpStatus.OK);
		assertThat(count("billing_webhook_events")).isEqualTo(1);
		assertThat(processWebhooks.execute()).as("nada novo a processar").isZero();
		assertThat(output.getAll()).doesNotContain(event.eventId()).doesNotContain(ref);
		Map<String, Object> stored = jdbc.queryForMap("select provider, event_type, object_ref, livemode from "
				+ "billing_webhook_events");
		assertThat(stored).containsEntry("provider", "SIMULATED").containsEntry("event_type",
				"customer.subscription.updated").containsEntry("livemode", false);
	}

	@Test
	void eventsOutOfOrderAndUnknownTypesAreHarmless() throws Exception {
		String session = sessionOf(checkout(workspace, "PLUS"));
		String ref = simulated.payCheckout(session);

		// A atualização chega antes de a assinatura existir localmente: ignorada, sem efeito.
		post(signedEvent("customer.subscription.created", ref));
		// Tipo fora da lista e o aviso de fim do trial (só registrado).
		post(signedEvent("charge.succeeded", "ch_1"));
		post(signedEvent("customer.subscription.trial_will_end", ref));
		assertThat(processWebhooks.execute()).isEqualTo(3);
		assertThat(count("subscriptions")).isZero();
		assertThat(eventStatuses()).containsExactlyInAnyOrder("IGNORED", "IGNORED", "PROCESSED");
		assertThat(jdbc.queryForObject("select last_error_code from billing_webhook_events where event_type = "
				+ "'customer.subscription.created'", String.class)).isEqualTo("UNKNOWN_SUBSCRIPTION");
		assertThat(jdbc.queryForObject("select last_error_code from billing_webhook_events where event_type = "
				+ "'charge.succeeded'", String.class)).isEqualTo("UNHANDLED_TYPE");

		// O checkout concluído cria a assinatura; o resto do que sobrou não muda nada.
		post(signedEvent("checkout.session.completed", session));
		processWebhooks.execute();
		assertThat(count("subscriptions")).isEqualTo(1);
		assertThat(jdbc.queryForObject("select created_by::text from subscriptions", String.class))
				.as("sem pessoa logada, created_by é o OWNER do Workspace (a Ana; só existe o papel OWNER)")
				.isEqualTo(jdbc.queryForObject("select id::text from users", String.class));

		// Um evento velho (invoice.paid) chega depois da falha: vale o estado atual do provedor, não o do evento.
		simulated.failPayment(ref);
		post(signedEvent("invoice.paid", ref));
		processWebhooks.execute();
		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("PAST_DUE");
		post(signedEvent("customer.subscription.updated", ref));
		processWebhooks.execute();
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED", "PAYMENT_FAILED");
	}

	@Test
	void aProviderOutageRetriesWithBackoffAndThenFails() throws Exception {
		String ref = subscribe("PLUS");
		simulated.failPayment(ref);
		post(signedEvent("invoice.payment_failed", ref));
		simulated.setUnavailable(true);
		double failedBefore = meters.counter("shf.billing.webhook.events", "state", "failed").count();

		assertThat(processWebhooks.execute()).isEqualTo(1);

		Map<String, Object> event = jdbc.queryForMap("select status, attempts, next_attempt_at, last_error_code "
				+ "from billing_webhook_events");
		assertThat(event).containsEntry("status", "PENDING").containsEntry("attempts", 1)
				.containsEntry("last_error_code", "PROVIDER_UNAVAILABLE");
		assertThat(((java.sql.Timestamp) event.get("next_attempt_at")).toInstant()).isAfter(Instant.now());
		assertThat(processWebhooks.execute()).as("ainda não venceu o backoff").isZero();
		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("ACTIVE");

		for (int attempt = 2; attempt <= 10; attempt++) {
			jdbc.update("update billing_webhook_events set next_attempt_at = now() - interval '1 second'");
			assertThat(processWebhooks.execute()).isEqualTo(1);
		}
		assertThat(jdbc.queryForMap("select status, attempts from billing_webhook_events"))
				.containsEntry("status", "FAILED").containsEntry("attempts", 10);
		assertThat(meters.counter("shf.billing.webhook.events", "state", "failed").count() - failedBefore)
				.isEqualTo(1.0);

		simulated.setUnavailable(false);
		jdbc.update("update billing_webhook_events set next_attempt_at = now() - interval '1 second'");
		assertThat(processWebhooks.execute()).as("FAILED não volta à fila sozinho").isZero();
	}

	@Test
	void anEventWithAnotherWorkspacesMetadataNeverMixesData() throws Exception {
		String ref = subscribe("PLUS");
		String otherWorkspace = read(mvc.post().uri(ME).with(bruno()).exchange(), "$.workspaceId").toString();
		simulated.reassignWorkspace(ref, new com.smarthealthfinance.identity.domain.valueobject.WorkspaceId(
				UUID.fromString(otherWorkspace)));
		simulated.failPayment(ref);

		post(signedEvent("invoice.payment_failed", ref));
		processWebhooks.execute();

		assertThat(jdbc.queryForMap("select status, last_error_code from billing_webhook_events"))
				.containsEntry("status", "FAILED").containsEntry("last_error_code", "WORKSPACE_MISMATCH");
		assertThat(jdbc.queryForObject("select status from subscriptions where workspace_id = ?::uuid", String.class,
				workspace)).as("a assinatura da Ana não mudou").isEqualTo("ACTIVE");
		assertThat(jdbc.queryForObject("select count(*) from subscriptions where workspace_id = ?::uuid",
				Integer.class, otherWorkspace)).as("nada nasce no outro Workspace").isZero();
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED");
	}

	@Test
	void aSecondPaidSessionForAWorkspaceThatAlreadySubscribedFailsWithoutCreatingAnything() throws Exception {
		// A sessão foi aberta antes de a primeira assinatura existir (o checkout só barra o que já está vigente).
		String lateSession = sessionOf(checkout(workspace, "PRO"));
		subscribe("PLUS");
		simulated.payCheckout(lateSession);

		MvcTestResult confirmed = confirm(workspace, lateSession);
		post(signedEvent("checkout.session.completed", lateSession));
		processWebhooks.execute();

		assertThat(confirmed).hasStatus(HttpStatus.CONFLICT);
		assertThat(read(confirmed, "$.code")).isEqualTo("SUBSCRIPTION_ACTIVE");
		assertThat(jdbc.queryForMap("select status, last_error_code from billing_webhook_events"))
				.containsEntry("status", "FAILED").containsEntry("last_error_code", "SUBSCRIPTION_CONFLICT");
		assertThat(count("subscriptions")).isEqualTo(1);
		assertThat(jdbc.queryForObject("select plan from subscriptions", String.class)).isEqualTo("PLUS");
	}

	@Test
	void aCheckoutSessionOfAnotherWorkspaceIsNotFound() throws Exception {
		String otherWorkspace = read(mvc.post().uri(ME).with(bruno()).exchange(), "$.workspaceId").toString();
		String session = sessionOf(checkout(workspace, "PLUS"));
		simulated.payCheckout(session);

		MvcTestResult foreign = mvc.post().uri(CONFIRM, otherWorkspace, session).with(bruno()).exchange();
		MvcTestResult unknown = mvc.post().uri(CONFIRM, otherWorkspace, "cs_sim_inexistente").with(bruno()).exchange();
		MvcTestResult outsider = mvc.post().uri(CONFIRM, workspace, session).with(bruno()).exchange();

		assertThat(foreign).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(read(foreign, "$.code")).isEqualTo("CHECKOUT_NOT_FOUND");
		assertThat(unknown).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(read(unknown, "$.code")).isEqualTo("CHECKOUT_NOT_FOUND");
		assertThat(outsider).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(read(outsider, "$.code")).isEqualTo("WORKSPACE_NOT_FOUND");
		assertThat(count("subscriptions")).isZero();
	}

	@Test
	void oversizedAndUnexpectedWebhookRequestsAreRefused() throws Exception {
		byte[] huge = new byte[70 * 1024];
		java.util.Arrays.fill(huge, (byte) 'a');

		assertThat(mvc.post().uri(WEBHOOK).header("Stripe-Signature", "t=1,v1=x").contentType(MediaType.APPLICATION_JSON)
				.content(huge).exchange()).hasStatus(HttpStatus.CONTENT_TOO_LARGE);

		// Só POST /webhooks/billing/stripe é público; o resto de /webhooks/** não abre.
		assertThat(mvc.get().uri(WEBHOOK).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(mvc.put().uri(WEBHOOK).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(mvc.post().uri("/webhooks/billing/outro").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(mvc.post().uri("/webhooks/billing/stripe/extra").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(mvc.post().uri("/webhooks/stripe").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(mvc.post().uri("/webhooks").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	@Test
	void processedAndIgnoredEventsPastTheRetentionArePurgedButFailedOnesStay() {
		insertEvent("evt_old_processed", "PROCESSED", 91);
		insertEvent("evt_old_ignored", "IGNORED", 120);
		insertEvent("evt_old_failed", "FAILED", 200);
		insertEvent("evt_recent_processed", "PROCESSED", 10);
		insertEvent("evt_pending", "PENDING", 0);

		assertThat(purge.execute()).isEqualTo(2);

		assertThat(jdbc.queryForList("select event_id from billing_webhook_events order by event_id", String.class))
				.containsExactly("evt_old_failed", "evt_pending", "evt_recent_processed");
	}

	// --- reconciliação -----------------------------------------------------------------------------------------

	@Test
	void reconciliationAppliesDivergencesWithTheReconciledCauseAndNeverCreates() throws Exception {
		String ref = subscribe("PLUS");
		// Uma sessão paga (de outro Workspace) sem webhook nem confirmação não vira assinatura por reconciliação.
		String otherWorkspace = read(mvc.post().uri(ME).with(bruno()).exchange(), "$.workspaceId").toString();
		String orphanSession = sessionOf(mvc.post().uri(CHECKOUT, otherWorkspace).with(bruno())
				.contentType(MediaType.APPLICATION_JSON).content("{\"plan\":\"PRO\"}").exchange());
		simulated.payCheckout(orphanSession);
		assertThat(reconcile.execute()).isEqualTo(new ReconcileSubscriptions.Summary(1, 0, false));
		double before = meters.counter("shf.billing.reconciliation.divergences").count();

		simulated.failPayment(ref);
		ReconcileSubscriptions.Summary diverged = reconcile.execute();

		assertThat(diverged).isEqualTo(new ReconcileSubscriptions.Summary(1, 1, false));
		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("PAST_DUE");
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED", "RECONCILED");
		assertThat(meters.counter("shf.billing.reconciliation.divergences").count() - before).isEqualTo(1.0);
		assertThat(reconcile.execute()).as("sem divergência na segunda rodada")
				.isEqualTo(new ReconcileSubscriptions.Summary(1, 0, false));
		assertThat(orphanSession).isNotBlank();
		assertThat(count("subscriptions")).isEqualTo(1);
	}

	@Test
	void aProviderFailureSkipsTheReconciliationRoundWithoutChangingAnything() throws Exception {
		String ref = subscribe("PLUS");
		simulated.failPayment(ref);
		simulated.setUnavailable(true);
		double before = meters.counter("shf.billing.reconciliation.runs", "result", "skipped").count();

		ReconcileSubscriptions.Summary summary = reconcile.execute();

		assertThat(summary.skipped()).isTrue();
		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("ACTIVE");
		assertThat(count("subscription_audit")).isEqualTo(1);
		assertThat(meters.counter("shf.billing.reconciliation.runs", "result", "skipped").count() - before)
				.isEqualTo(1.0);
	}

	// --- indisponibilidade ---------------------------------------------------------------------------------------

	@Test
	void whenTheProviderIsDownEveryActionIs503AndNothingChanges() throws Exception {
		simulated.setUnavailable(true);
		assertThat(checkout(workspace, "PLUS")).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
		assertThat(count("billing_customers")).as("nada local mudou").isZero();
		simulated.setUnavailable(false);
		subscribe("PRO");
		int audits = count("subscription_audit");
		int outbox = count("outbox_events");
		String before = jdbc.queryForObject("select status || plan || coalesce(pending_plan, '') from subscriptions",
				String.class);
		double failures = meters.counter("shf.billing.provider.failures", "operation", "changePlan").count();
		simulated.setUnavailable(true);

		for (MvcTestResult result : List.of(changePlan(workspace, "PLUS"), post(SUBSCRIPTION + "/cancel", workspace),
				post(PAYMENT_METHOD, workspace), confirm(workspace, "cs_sim_qualquer"))) {
			assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
			assertThat(read(result, "$.code")).isEqualTo("BILLING_UNAVAILABLE");
		}

		assertThat(count("subscription_audit")).isEqualTo(audits);
		assertThat(count("outbox_events")).isEqualTo(outbox);
		assertThat(jdbc.queryForObject("select status || plan || coalesce(pending_plan, '') from subscriptions",
				String.class)).isEqualTo(before);
		assertThat(meters.counter("shf.billing.provider.failures", "operation", "changePlan").count() - failures)
				.isEqualTo(1.0);
		MvcTestResult stillThere = mvc.get().uri(SUBSCRIPTION, workspace).with(ana()).exchange();
		assertThat(read(stillThere, "$.plan")).as("os entitlements vigentes continuam").isEqualTo("PRO");
	}

	// --- concorrência ------------------------------------------------------------------------------------------

	@Test
	void simultaneousConfirmationsAndTheWebhookCreateExactlyOneSubscription() throws Exception {
		// A corrida é curta: repete a rodada para pegar a janela entre a leitura e a inserção.
		for (int round = 0; round < 8; round++) {
			setUp();
			raceOnce();
		}
	}

	private void raceOnce() throws Exception {
		String session = sessionOf(checkout(workspace, "PLUS"));
		simulated.payCheckout(session);
		post(signedEvent("checkout.session.completed", session));
		int workers = 5;
		ExecutorService pool = Executors.newFixedThreadPool(workers);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<Future<Integer>> futures = new ArrayList<>();
			for (int i = 0; i < workers - 1; i++) {
				futures.add(pool.submit(() -> {
					start.await();
					return confirm(workspace, session).getResponse().getStatus();
				}));
			}
			futures.add(pool.submit(() -> {
				start.await();
				processWebhooks.execute();
				return 200;
			}));
			start.countDown();
			for (Future<Integer> future : futures) {
				assertThat(future.get()).isEqualTo(200);
			}
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(count("subscriptions")).isEqualTo(1);
		assertThat(causes()).containsExactly("CHECKOUT_COMPLETED");
		assertThat(eventCount("subscription.changed")).isEqualTo(1);
	}

	// --- trial do provedor, saltos de estado e expiração consultando o provedor --------------------------------------

	@Test
	void theProviderTrialCanChangePlanCancelAndResumeAndPastDueStaysBlocked() throws Exception {
		mvc.post().uri(SUBSCRIPTION + "/trial", workspace).with(ana()).exchange();
		String ref = subscribe("PRO");

		MvcTestResult downgraded = changePlan(workspace, "PLUS");
		assertThat(downgraded).hasStatus(HttpStatus.OK);
		assertThat(read(downgraded, "$.plan")).as("no trial o downgrade vale já").isEqualTo("PLUS");
		assertThat(read(downgraded, "$.pendingPlan")).isNull();
		assertThat(read(downgraded, "$.status")).isEqualTo("TRIALING");
		assertThat(read(changePlan(workspace, "PRO"), "$.plan")).isEqualTo("PRO");

		MvcTestResult canceled = post(SUBSCRIPTION + "/cancel", workspace);
		assertThat(canceled).hasStatus(HttpStatus.OK);
		assertThat(read(canceled, "$.status")).isEqualTo("CANCELED");
		assertThat(read(canceled, "$.cancelAtPeriodEnd")).isEqualTo(true);
		assertThat(read(canceled, "$.plan")).as("o direito vai até o fim do trial").isEqualTo("PRO");
		assertThat(post(SUBSCRIPTION + "/cancel", workspace)).as("idempotente").hasStatus(HttpStatus.OK);

		MvcTestResult resumed = post(SUBSCRIPTION + "/resume", workspace);
		assertThat(read(resumed, "$.status")).isEqualTo("TRIALING");
		assertThat(read(resumed, "$.cancelAtPeriodEnd")).isEqualTo(false);
		assertThat(causes()).containsSubsequence("CHECKOUT_COMPLETED", "PLAN_CHANGED", "PLAN_CHANGED",
				"CANCEL_REQUESTED", "RESUMED");

		simulated.firstInvoicePaid(ref);
		simulated.failPayment(ref);
		post(signedEvent("invoice.payment_failed", ref));
		processWebhooks.execute();
		assertThat(jdbc.queryForObject("select status from subscriptions where origin = 'PROVIDER'", String.class))
				.isEqualTo("PAST_DUE");
		for (MvcTestResult blocked : List.of(post(SUBSCRIPTION + "/cancel", workspace), changePlan(workspace, "PLUS"))) {
			assertThat(blocked).hasStatus(HttpStatus.CONFLICT);
			assertThat(read(blocked, "$.code")).isEqualTo("SUBSCRIPTION_NOT_ACTIVE");
		}
	}

	@Test
	void aStateJumpIsRecordedAsTwoTransitionsThroughActiveWithTheSameProviderEvent() throws Exception {
		mvc.post().uri(SUBSCRIPTION + "/trial", workspace).with(ana()).exchange();
		String ref = subscribe("PLUS");
		simulated.firstInvoicePaid(ref);
		simulated.failPayment(ref);
		SignedEvent failed = signedEvent("invoice.payment_failed", ref);
		post(failed);
		processWebhooks.execute();

		// TRIALING -> PAST_DUE: ativou e falhou, duas linhas de auditoria e dois eventos, com o mesmo evento de origem.
		assertThat(jdbc.queryForList("select cause from subscription_audit where provider_event_id = ?", String.class,
				failed.eventId())).containsExactlyInAnyOrder("PROVIDER", "PAYMENT_FAILED");
		assertThat(jdbc.queryForList("select from_status || '>' || to_status from subscription_audit where "
				+ "provider_event_id = ?", String.class, failed.eventId()))
				.containsExactlyInAnyOrder("TRIALING>ACTIVE", "ACTIVE>PAST_DUE");
		assertThat(events("subscription.changed").stream().filter(e -> "PAYMENT_FAILED".equals(e.get("cause"))
				|| ("PROVIDER".equals(e.get("cause")) && "ACTIVE".equals(e.get("status")))).count()).isEqualTo(2);
		assertThat(jdbc.queryForObject("select status from subscriptions where origin = 'PROVIDER'", String.class))
				.isEqualTo("PAST_DUE");

		// PAST_DUE -> CANCELED: pagou e cancelou. Nunca "recuperado" sozinho.
		simulated.recoverPayment(ref);
		simulated.cancelAtPeriodEnd(ref, null);
		SignedEvent canceled = signedEvent("customer.subscription.updated", ref);
		post(canceled);
		processWebhooks.execute();

		assertThat(jdbc.queryForList("select cause from subscription_audit where provider_event_id = ?", String.class,
				canceled.eventId())).containsExactlyInAnyOrder("PAYMENT_RECOVERED", "CANCEL_REQUESTED");
		assertThat(jdbc.queryForMap("select status, grace_ends_at from subscriptions where origin = 'PROVIDER'"))
				.containsEntry("status", "CANCELED").containsEntry("grace_ends_at", null);
	}

	/** Vence o prazo da assinatura do provedor há {@code hours} horas (o ciclo recua junto). */
	private void makeProviderDue(int hours) {
		jdbc.update("update subscriptions set current_period_start = now() - interval '60 days', "
				+ "current_period_end = now() - make_interval(hours => ?) where origin = 'PROVIDER'", hours);
	}

	@Test
	void anOverdueProviderTrialIsCheckedWithTheProviderBeforeExpiring() throws Exception {
		mvc.post().uri(SUBSCRIPTION + "/trial", workspace).with(ana()).exchange();
		String ref = subscribe("PLUS");
		simulated.firstInvoicePaid(ref);
		makeProviderDue(1);

		assertThat(expire.execute()).as("o provedor diz que cobrou: não expira").isZero();

		assertThat(jdbc.queryForMap("select status, current_period_end > now() as renewed from subscriptions where "
				+ "origin = 'PROVIDER'")).containsEntry("status", "ACTIVE").containsEntry("renewed", true);
		assertThat(causes().get(causes().size() - 1)).as("a causa é a deduzida, não RECONCILED").isEqualTo("PROVIDER");
	}

	@Test
	void withTheProviderDownAnOverdueRowWaitsForTheMarginAndThenExpires() throws Exception {
		mvc.post().uri(SUBSCRIPTION + "/trial", workspace).with(ana()).exchange();
		subscribe("PLUS");
		makeProviderDue(1);
		simulated.setUnavailable(true);

		assertThat(expire.execute()).as("dentro da margem de 24 h: espera").isZero();
		assertThat(jdbc.queryForObject("select status from subscriptions where origin = 'PROVIDER'", String.class))
				.isEqualTo("TRIALING");

		makeProviderDue(25);
		assertThat(expire.execute()).as("passada a margem: expira como antes").isEqualTo(1);
		assertThat(jdbc.queryForObject("select status from subscriptions where origin = 'PROVIDER'", String.class))
				.isEqualTo("EXPIRED");
		assertThat(causes().get(causes().size() - 1)).isEqualTo("PERIOD_ENDED");
	}

	@Test
	void anOverdueRowTheProviderSaysIsCanceledExpires() throws Exception {
		String ref = subscribe("PLUS");
		post(SUBSCRIPTION + "/cancel", workspace);
		makeProviderDue(2);
		simulated.endSubscription(ref);

		assertThat(expire.execute()).as("encerrada pelo provedor, não pelo job: não conta").isZero();

		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("EXPIRED");
		assertThat(causes().get(causes().size() - 1)).isEqualTo("PROVIDER");
		assertThat(expire.execute()).as("terminal: nada mais a fazer").isZero();
	}

	// --- cliente, reserva do webhook e conflito de identidade ------------------------------------------------------

	@Test
	void theCheckoutUsesTheCustomerThatWonAndThePortalPrefersTheSubscriptionsOwn() throws Exception {
		jdbc.update("insert into billing_customers (workspace_id, provider, customer_id, created_at) "
				+ "values (?::uuid, 'SIMULATED', 'cus_sim_preexistente', now())", workspace);

		subscribe("PLUS");

		assertThat(jdbc.queryForObject("select provider_customer_id from subscriptions", String.class))
				.isEqualTo("cus_sim_preexistente");
		assertThat(jdbc.queryForObject("select customer_id from billing_customers", String.class))
				.isEqualTo("cus_sim_preexistente");

		jdbc.update("update billing_customers set customer_id = 'cus_sim_da_tabela'");
		MvcTestResult portal = post(PAYMENT_METHOD, workspace);
		assertThat((String) read(portal, "$.url")).endsWith("/cus_sim_preexistente");
	}

	@Test
	void aSnapshotFromAnotherCustomerOrWorkspaceIsAConflictNotAServerError() throws Exception {
		String ref = subscribe("PLUS");
		simulated.reassignCustomer(ref, "cus_sim_de_outro");

		MvcTestResult cancel = post(SUBSCRIPTION + "/cancel", workspace);
		assertThat(cancel).hasStatus(HttpStatus.CONFLICT);
		assertThat(read(cancel, "$.code")).isEqualTo("CONFLICT");
		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("ACTIVE");

		simulated.failPayment(ref);
		post(signedEvent("invoice.payment_failed", ref));
		processWebhooks.execute();
		assertThat(jdbc.queryForMap("select status, last_error_code from billing_webhook_events"))
				.containsEntry("status", "FAILED").containsEntry("last_error_code", "WORKSPACE_MISMATCH");
	}

	@Test
	void claimedWebhookEventsAreLeasedSoNoOneElseTakesThemWhileTheyAreProcessed() throws Exception {
		post(signedEvent("customer.subscription.updated", "sub_sim_qualquer"));

		var first = queue.claim(com.smarthealthfinance.monetization.domain.enums.BillingProviderCode.SIMULATED,
				Instant.now(), 10, Duration.ofMinutes(2), 10);
		var second = queue.claim(com.smarthealthfinance.monetization.domain.enums.BillingProviderCode.SIMULATED,
				Instant.now(), 10, Duration.ofMinutes(2), 10);

		assertThat(first).hasSize(1);
		assertThat(second).as("a reserva esconde o evento da fila").isEmpty();
		assertThat(jdbc.queryForObject("select status from billing_webhook_events", String.class)).isEqualTo("PENDING");
		assertThat(jdbc.queryForObject("select next_attempt_at > now() + interval '1 minute' from "
				+ "billing_webhook_events", Boolean.class)).isTrue();
	}

	@Test
	void anExpiredLeaseReclaimsTheEventAndCountsEachAttemptAndALateSaveNeverOverwritesAFinishedEvent() throws Exception {
		post(signedEvent("customer.subscription.updated", "sub_sim_qualquer"));
		var sim = com.smarthealthfinance.monetization.domain.enums.BillingProviderCode.SIMULATED;

		var first = queue.claim(sim, Instant.now(), 10, Duration.ofMinutes(2), 10);
		assertThat(first).hasSize(1);
		assertThat(first.get(0).attempts()).isEqualTo(1);
		assertThat(queue.claim(sim, Instant.now(), 10, Duration.ofMinutes(2), 10)).as("ainda reservado").isEmpty();

		jdbc.update("update billing_webhook_events set next_attempt_at = now() - interval '1 second'");
		var second = queue.claim(sim, Instant.now(), 10, Duration.ofMinutes(2), 10);
		assertThat(second).as("a reserva venceu: volta à fila").hasSize(1);
		assertThat(second.get(0).attempts()).isEqualTo(2);

		second.get(0).markProcessed(Instant.now());
		webhookEvents.save(second.get(0));
		first.get(0).markFailed("TARDIO", Instant.now());
		webhookEvents.save(first.get(0));

		assertThat(jdbc.queryForMap("select status, attempts, last_error_code from billing_webhook_events"))
				.containsEntry("status", "PROCESSED").containsEntry("attempts", 2).containsEntry("last_error_code", null);
	}

	@Test
	void anEventThatKeepsKillingTheWorkerEndsAsFailedAfterTheMaximumAttempts() throws Exception {
		post(signedEvent("customer.subscription.updated", "sub_sim_qualquer"));
		jdbc.update("update billing_webhook_events set attempts = 10");

		var claimed = queue.claim(com.smarthealthfinance.monetization.domain.enums.BillingProviderCode.SIMULATED,
				Instant.now(), 10, Duration.ofMinutes(2), 10);

		assertThat(claimed).isEmpty();
		assertThat(jdbc.queryForMap("select status, last_error_code from billing_webhook_events"))
				.containsEntry("status", "FAILED").containsEntry("last_error_code", "LEASE_EXPIRED");
	}

	@Test
	void aCanceledSubscriptionTheProviderSaysIsPastDueResumesThenFailsWithTheSameEvent() throws Exception {
		String ref = subscribe("PLUS");
		post(SUBSCRIPTION + "/cancel", workspace);
		simulated.failPayment(ref);
		SignedEvent failed = signedEvent("invoice.payment_failed", ref);

		post(failed);
		processWebhooks.execute();

		assertThat(jdbc.queryForList("select from_status || '>' || to_status || ':' || cause from subscription_audit "
				+ "where provider_event_id = ?", String.class, failed.eventId()))
				.containsExactlyInAnyOrder("CANCELED>ACTIVE:RESUMED", "ACTIVE>PAST_DUE:PAYMENT_FAILED");
		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("PAST_DUE");
	}

	@Test
	void aTransitionTheProviderCannotMakeFailsTheEventAtOnceWithoutRetrying() throws Exception {
		String ref = subscribe("PLUS");
		simulated.forceState(ref, com.smarthealthfinance.monetization.domain.enums.ProviderState.TRIALING);

		post(signedEvent("customer.subscription.updated", ref));
		processWebhooks.execute();

		assertThat(jdbc.queryForMap("select status, attempts, last_error_code from billing_webhook_events"))
				.containsEntry("status", "FAILED").containsEntry("attempts", 1)
				.containsEntry("last_error_code", "INVALID_TRANSITION");
		assertThat(jdbc.queryForObject("select status from subscriptions", String.class)).isEqualTo("ACTIVE");
	}

	@Test
	void theOwnerOfAnUnknownWorkspaceIsNotFound() {
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> accessGuard.ownerOf(
				new com.smarthealthfinance.identity.domain.valueobject.WorkspaceId(UUID.randomUUID())))
				.isInstanceOf(com.smarthealthfinance.identity.application.exception.WorkspaceNotFoundException.class);
	}

	// ---------------------------------------------------------------------------------------------------------------

	/** Checkout, pagamento e confirmação do plano; devolve a referência da assinatura no provedor. */
	private String subscribe(String plan) throws Exception {
		String session = sessionOf(checkout(workspace, plan));
		String ref = simulated.payCheckout(session);
		assertThat(confirm(workspace, session)).hasStatus(HttpStatus.OK);
		return ref;
	}

	private MvcTestResult checkout(String workspaceId, String plan) {
		return mvc.post().uri(CHECKOUT, workspaceId).with(ana()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"plan\":\"" + plan + "\"}").exchange();
	}

	private MvcTestResult confirm(String workspaceId, String session) {
		return mvc.post().uri(CONFIRM, workspaceId, session).with(ana()).exchange();
	}

	private MvcTestResult changePlan(String workspaceId, String plan) {
		return mvc.post().uri(SUBSCRIPTION + "/plan", workspaceId).with(ana()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"plan\":\"" + plan + "\"}").exchange();
	}

	private MvcTestResult post(String template, String workspaceId) {
		return mvc.post().uri(template, workspaceId).with(ana()).exchange();
	}

	private static String sessionOf(MvcTestResult started) throws Exception {
		assertThat(started).hasStatus(HttpStatus.CREATED);
		String url = (String) read(started, "$.url");
		return url.substring(url.lastIndexOf('/') + 1);
	}

	private SignedEvent signedEvent(String type, String objectRef) {
		return simulated.signedEvent(type, objectRef);
	}

	/** Entrega ao webhook um evento novo assinado pelo provedor simulado. */
	private MvcTestResult webhook(String type, String objectRef) {
		return post(signedEvent(type, objectRef));
	}

	private MvcTestResult post(SignedEvent event) {
		return webhookRaw(event.body(), event.signature());
	}

	private MvcTestResult webhookRaw(byte[] body, String signature) {
		return mvc.post().uri(WEBHOOK).header("Stripe-Signature", signature).contentType(MediaType.APPLICATION_JSON)
				.content(body).exchange();
	}

	private void insertEvent(String eventId, String status, int daysAgo) {
		jdbc.update("insert into billing_webhook_events (id, provider, event_id, event_type, livemode, received_at, "
				+ "status, attempts, next_attempt_at, processed_at) values (?, 'SIMULATED', ?, 'invoice.paid', false, "
				+ "now(), ?, 1, now(), case when ? = 'PENDING' then null else now() - make_interval(days => ?) end)",
				UUID.randomUUID(), eventId, status, status, daysAgo);
	}

	private List<String> eventStatuses() {
		return jdbc.queryForList("select status from billing_webhook_events", String.class);
	}

	private List<String> causes() {
		return jdbc.queryForList("select cause from subscription_audit order by occurred_at, id", String.class);
	}

	private int count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Integer.class);
	}

	private int eventCount(String type) {
		return jdbc.queryForObject("select count(*) from outbox_events where event_type = ?", Integer.class, type);
	}

	@SuppressWarnings("unchecked")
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

	private Map<String, Object> event(String type, String cause) {
		List<Map<String, Object>> found = events(type).stream().filter(e -> cause.equals(e.get("cause"))).toList();
		assertThat(found).hasSize(1);
		return found.get(0);
	}

	private static RequestPostProcessor ana() {
		return jwt().jwt(token -> token.subject("sub-ana").claim("iss", ISSUER).claim("email", "ana@example.com")
				.claim("name", "Ana"));
	}

	private static RequestPostProcessor bruno() {
		return jwt().jwt(token -> token.subject("sub-bruno").claim("iss", ISSUER).claim("email", "bruno@example.com")
				.claim("name", "Bruno"));
	}

	private static String body(MvcTestResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static Object read(MvcTestResult result, String path) throws Exception {
		return JsonPath.read(body(result), path);
	}

}
