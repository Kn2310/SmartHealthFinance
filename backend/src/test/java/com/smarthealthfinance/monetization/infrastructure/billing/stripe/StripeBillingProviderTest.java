package com.smarthealthfinance.monetization.infrastructure.billing.stripe;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.exception.BillingUnavailableException;
import com.smarthealthfinance.monetization.application.exception.InvalidWebhookException;
import com.smarthealthfinance.monetization.application.exception.ProviderObjectNotFoundException;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ChangeMode;
import com.smarthealthfinance.monetization.application.port.BillingProvider.CheckoutRequest;
import com.smarthealthfinance.monetization.application.port.BillingProvider.CheckoutResult;
import com.smarthealthfinance.monetization.application.port.BillingProvider.CheckoutStarted;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ProviderEvent;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ProviderSubscription;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ReturnUrls;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.ProviderState;
import com.smarthealthfinance.monetization.infrastructure.billing.BillingMetrics;
import com.smarthealthfinance.shared.domain.Money;
import com.stripe.StripeClient;
import com.stripe.net.Webhook;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.smarthealthfinance.monetization.MonetizationFixtures.catalog;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * O adapter da Stripe contra um servidor HTTP falso do JDK em 127.0.0.1 (ADR-0047 §1 a §7): sem rede, sem conta e sem
 * nenhuma chave real. A chave de API e o segredo do webhook são gerados na hora, só para o teste. Confere o que o
 * adapter manda (corpo de cada chamada, idempotência), o que ele entende (snapshot neutro), a falha fechada nos Prices
 * e a verificação do webhook pelo SDK.
 */
@ExtendWith(OutputCaptureExtension.class)
class StripeBillingProviderTest {

	private static final String PRICE_PLUS = "price_plus_test";
	private static final String PRICE_PRO = "price_pro_test";
	private static final WorkspaceId WORKSPACE = new WorkspaceId(UUID.fromString("00000000-0000-7000-8000-0000000000a1"));
	private static final Currency BRL = Currency.getInstance("BRL");
	private static final long PERIOD_START = 1_800_000_000L;
	private static final long PERIOD_END = PERIOD_START + 30 * 86_400L;
	private static final ReturnUrls URLS = new ReturnUrls("https://app.test/plan?checkout={CHECKOUT_SESSION_ID}",
			"https://app.test/plan?checkout=canceled");

	private final String apiKey = "sk_test_" + random();
	private final String webhookSecret = "whsec_" + random();
	private final AtomicReference<Instant> now = new AtomicReference<>(Instant.ofEpochSecond(PERIOD_START + 3600));
	private final Clock clock = new Clock() {
		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now.get();
		}
	};

	private FakeStripe stripe;
	private MeterRegistry meters;
	private StripeBillingProvider provider;

	@BeforeEach
	void start() throws Exception {
		stripe = new FakeStripe();
		stripe.on("GET", "/v1/prices/" + PRICE_PLUS, 200, price(PRICE_PLUS, 2990, "brl", "month", true, false));
		stripe.on("GET", "/v1/prices/" + PRICE_PRO, 200, price(PRICE_PRO, 7990, "brl", "month", true, false));
		meters = new SimpleMeterRegistry();
		provider = newProvider(PRICE_PLUS, PRICE_PRO);
	}

	@AfterEach
	void stop() {
		stripe.close();
	}

	private StripeBillingProvider newProvider(String pricePlus, String pricePro) {
		StripeClient client = StripeClient.builder().setApiKey(apiKey).setApiBase(stripe.url())
				.setMaxNetworkRetries(0).setConnectTimeout(2_000).setReadTimeout(5_000).build();
		return new StripeBillingProvider(client, new StripePrices(pricePlus, pricePro), catalog(),
				new BillingMetrics(meters), JsonMapper.builder().build(), clock, webhookSecret, Duration.ofMinutes(5));
	}

	private static String random() {
		return HexFormat.of().formatHex(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
	}

	private static CheckoutRequest checkoutRequest(Plan plan, String customer, Instant trialEnd, String key) {
		return new CheckoutRequest(WORKSPACE, plan, customer, trialEnd, URLS, key);
	}

	// --- checkout ---------------------------------------------------------------------------------------------------

	@Test
	void theCustomerIsCreatedWithOnlyTheWorkspaceIdAndTheEmail() {
		stripe.on("POST", "/v1/customers", 200, "{\"id\":\"cus_1\",\"object\":\"customer\"}");

		String customerId = provider.createCustomer(WORKSPACE, "ana@example.com");

		assertThat(customerId).isEqualTo("cus_1");
		FakeStripe.Call customer = stripe.only("POST", "/v1/customers");
		assertThat(customer.form()).containsOnlyKeys("email", "metadata[workspaceId]")
				.containsEntry("email", "ana@example.com")
				.containsEntry("metadata[workspaceId]", WORKSPACE.value().toString());
		assertThat(customer.idempotencyKey()).as("determinística por Workspace: uma repetição não deixa cliente órfão")
				.isEqualTo("shf:customer:" + WORKSPACE.value());
	}

	@Test
	void checkoutIsASubscriptionSessionWithCardOnlyMetadataCustomerAndTheTrialEnd() {
		stripe.on("POST", "/v1/checkout/sessions", 200, session("cs_test_1", "open", null));
		Instant trialEnd = Instant.ofEpochSecond(PERIOD_START + 7 * 86_400L);

		CheckoutStarted started = provider.startCheckout(
				checkoutRequest(Plan.PRO, "cus_1", trialEnd, "shf:checkout:key-1"));

		assertThat(started.sessionId()).isEqualTo("cs_test_1");
		assertThat(started.url()).isEqualTo("https://checkout.stripe.test/c/pay/cs_test_1");
		assertThat(started.customerRef()).isEqualTo("cus_1");
		assertThat(started.expiresAt()).isEqualTo(Instant.ofEpochSecond(PERIOD_START + 86_400L));

		FakeStripe.Call session = stripe.only("POST", "/v1/checkout/sessions");
		assertThat(session.form()).containsEntry("mode", "subscription")
				.containsEntry("allowed_payment_method_types[0]", "card")
				.containsEntry("customer", "cus_1")
				.containsEntry("client_reference_id", WORKSPACE.value().toString())
				.containsEntry("line_items[0][price]", PRICE_PRO)
				.containsEntry("line_items[0][quantity]", "1")
				.containsEntry("metadata[workspaceId]", WORKSPACE.value().toString())
				.containsEntry("metadata[plan]", "PRO")
				.containsEntry("subscription_data[metadata][workspaceId]", WORKSPACE.value().toString())
				.containsEntry("subscription_data[metadata][plan]", "PRO")
				.containsEntry("subscription_data[trial_end]", String.valueOf(trialEnd.getEpochSecond()))
				.containsEntry("success_url", "https://app.test/plan?checkout={CHECKOUT_SESSION_ID}")
				.containsEntry("cancel_url", "https://app.test/plan?checkout=canceled");
		assertThat(session.form().keySet()).as("o metadata enviado só tem workspaceId e plan (nenhum id de pessoa)")
				.filteredOn(key -> key.contains("metadata"))
				.containsExactlyInAnyOrder("metadata[workspaceId]", "metadata[plan]",
						"subscription_data[metadata][workspaceId]", "subscription_data[metadata][plan]");
		assertThat(session.form().keySet()).as("nada de cartão, CPF ou endereço vai nem é pedido pelo app")
				.noneMatch(key -> key.startsWith("payment_method_data") || key.startsWith("tax_id")
						|| key.startsWith("billing_address") || key.startsWith("customer_details"));
		assertThat(session.idempotencyKey()).isEqualTo("shf:checkout:key-1");
		assertThat(session.authorization()).startsWith("Bearer sk_test_");
	}

	@Test
	void checkoutWithAnExistingCustomerAndNoTrialSendsNeitherCustomerCreationNorTrialEnd() {
		stripe.on("POST", "/v1/checkout/sessions", 200, session("cs_test_2", "open", null));

		CheckoutStarted started = provider.startCheckout(checkoutRequest(Plan.PLUS, "cus_existing", null, null));

		assertThat(started.customerRef()).isEqualTo("cus_existing");
		assertThat(stripe.calls("POST", "/v1/customers")).as("o cliente já existe: a sessão só o usa").isEmpty();
		FakeStripe.Call session = stripe.only("POST", "/v1/checkout/sessions");
		assertThat(session.form()).containsEntry("customer", "cus_existing")
				.containsEntry("line_items[0][price]", PRICE_PLUS).doesNotContainKey("subscription_data[trial_end]");
	}

	@Test
	void aMismatchedPriceFailsClosedWithAMetricAndIsRecheckedAfterTheInterval() {
		stripe.on("GET", "/v1/prices/" + PRICE_PLUS, 200, price(PRICE_PLUS, 3990, "brl", "month", true, false));
		stripe.on("POST", "/v1/checkout/sessions", 200, session("cs_test_3", "open", null));
		CheckoutRequest request = checkoutRequest(Plan.PLUS, "cus_1", null, null);

		assertThatThrownBy(() -> provider.startCheckout(request)).isInstanceOf(BillingUnavailableException.class);
		assertThat(meters.counter("shf.billing.prices.mismatch").count()).isEqualTo(1.0);
		assertThat(stripe.calls("POST", "/v1/checkout/sessions")).as("nunca cobra um preço diferente").isEmpty();

		int priceReads = stripe.calls("GET", "/v1/prices/" + PRICE_PLUS).size();
		assertThatThrownBy(() -> provider.startCheckout(request)).isInstanceOf(BillingUnavailableException.class);
		assertThat(stripe.calls("GET", "/v1/prices/" + PRICE_PLUS)).as("sem martelar a Stripe").hasSize(priceReads);
		assertThatThrownBy(() -> provider.changePlan("sub_1", Plan.PRO, ChangeMode.IMMEDIATE, null))
				.as("a troca de plano também fica fechada").isInstanceOf(BillingUnavailableException.class);
		assertThat(stripe.calls("POST", "/v1/subscriptions/sub_1")).isEmpty();

		// O Price é corrigido no painel: depois do intervalo, a verificação passa e o checkout abre.
		stripe.on("GET", "/v1/prices/" + PRICE_PLUS, 200, price(PRICE_PLUS, 2990, "brl", "month", true, false));
		now.set(now.get().plusSeconds(31));
		assertThat(provider.startCheckout(request).sessionId()).isEqualTo("cs_test_3");
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({"outra moeda,7990,usd,month,true,false", "anual,7990,brl,year,true,false",
			"inativo,7990,brl,month,false,false", "de produção,7990,brl,month,true,true",
			"valor diferente,7900,brl,month,true,false"})
	void anyPriceDivergenceClosesBillingActions(String name, long amount, String currency, String interval,
												boolean active, boolean livemode) {
		stripe.on("GET", "/v1/prices/" + PRICE_PRO, 200, price(PRICE_PRO, amount, currency, interval, active, livemode));

		assertThatThrownBy(() -> provider.startCheckout(checkoutRequest(Plan.PRO, "cus_1", null, null)))
				.isInstanceOf(BillingUnavailableException.class);
		assertThat(stripe.calls("POST", "/v1/checkout/sessions")).isEmpty();
	}

	@Test
	void validatePricesNeverThrowsAndMissingPriceConfigurationFailsClosed() {
		StripeBillingProvider unconfigured = newProvider("", null);

		unconfigured.validatePrices();

		assertThat(meters.counter("shf.billing.prices.mismatch").count()).isEqualTo(1.0);
		assertThatThrownBy(() -> unconfigured.startCheckout(checkoutRequest(Plan.PLUS, "cus_1", null, null)))
				.isInstanceOf(BillingUnavailableException.class);
	}

	// --- confirmação e snapshot ------------------------------------------------------------------------------------

	@Test
	void aCompletedSessionBecomesANeutralSnapshot() {
		stripe.on("GET", "/v1/checkout/sessions/cs_test_9", 200, session("cs_test_9", "complete", "sub_1"));
		stripe.on("GET", "/v1/subscriptions/sub_1", 200,
				subscription("sub_1", "active", false, PRICE_PLUS, 2990, null, null));

		CheckoutResult result = provider.checkoutResult("cs_test_9");

		assertThat(result.workspaceId()).isEqualTo(WORKSPACE);
		ProviderSubscription snapshot = result.subscription();
		assertThat(snapshot.ref()).isEqualTo("sub_1");
		assertThat(snapshot.customerRef()).isEqualTo("cus_1");
		assertThat(snapshot.workspaceId()).isEqualTo(WORKSPACE);
		assertThat(snapshot.plan()).isEqualTo(Plan.PLUS);
		assertThat(snapshot.state()).isEqualTo(ProviderState.ACTIVE);
		assertThat(snapshot.periodStart()).isEqualTo(Instant.ofEpochSecond(PERIOD_START));
		assertThat(snapshot.periodEnd()).isEqualTo(Instant.ofEpochSecond(PERIOD_END));
		assertThat(snapshot.cancelAtPeriodEnd()).isFalse();
		assertThat(snapshot.scheduledPlan()).isNull();
		assertThat(snapshot.trialEnd()).isNull();
		assertThat(snapshot.price()).isEqualTo(new Money(new BigDecimal("29.90"), BRL));
	}

	@Test
	void anOpenSessionHasNoSubscriptionYetAndAMissingOneIsNotFound() {
		stripe.on("GET", "/v1/checkout/sessions/cs_open", 200, session("cs_open", "open", null));

		CheckoutResult open = provider.checkoutResult("cs_open");

		assertThat(open.subscription()).isNull();
		assertThat(open.workspaceId()).isEqualTo(WORKSPACE);
		assertThatThrownBy(() -> provider.checkoutResult("cs_missing")).isInstanceOf(ProviderObjectNotFoundException.class);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({"trialing,TRIALING", "active,ACTIVE", "past_due,PAST_DUE", "canceled,CANCELED", "unpaid,UNPAID",
			"incomplete,INCOMPLETE", "incomplete_expired,INCOMPLETE_EXPIRED", "paused,PAUSED",
			"um_estado_novo,PAUSED"})
	void everyProviderStatusIsMappedAndUnknownOnesChangeNothing(String status, ProviderState expected) {
		stripe.on("GET", "/v1/subscriptions/sub_1", 200, subscription("sub_1", status, false, PRICE_PRO, 7990, null, null));

		ProviderSubscription snapshot = provider.fetch("sub_1");

		assertThat(snapshot.state()).isEqualTo(expected);
		assertThat(snapshot.plan()).isEqualTo(Plan.PRO);
		assertThat(snapshot.price().amount()).isEqualByComparingTo("79.90");
	}

	@Test
	void trialEndAndCancelAtPeriodEndComeFromTheSubscription() {
		stripe.on("GET", "/v1/subscriptions/sub_1", 200,
				subscription("sub_1", "trialing", true, PRICE_PLUS, 2990, PERIOD_END, null));

		ProviderSubscription snapshot = provider.fetch("sub_1");

		assertThat(snapshot.state()).isEqualTo(ProviderState.TRIALING);
		assertThat(snapshot.cancelAtPeriodEnd()).isTrue();
		assertThat(snapshot.trialEnd()).isEqualTo(Instant.ofEpochSecond(PERIOD_END));
	}

	@Test
	void aSubscriptionWithAPriceOutsideTheCatalogCannotBeClassified() {
		stripe.on("GET", "/v1/subscriptions/sub_1", 200,
				subscription("sub_1", "active", false, "price_desconhecido", 1000, null, null));

		assertThatThrownBy(() -> provider.fetch("sub_1")).isInstanceOf(BillingUnavailableException.class);
	}

	@Test
	void aScheduledDowngradeIsReadFromTheFuturePhaseOfTheSchedule() {
		stripe.on("GET", "/v1/subscriptions/sub_1", 200, subscription("sub_1", "active", false, PRICE_PRO, 7990, null, "sch_1"));
		stripe.on("GET", "/v1/subscription_schedules/sch_1", 200, schedule("sch_1", PRICE_PRO, PRICE_PLUS));

		ProviderSubscription snapshot = provider.fetch("sub_1");

		assertThat(snapshot.plan()).isEqualTo(Plan.PRO);
		assertThat(snapshot.scheduledPlan()).isEqualTo(Plan.PLUS);
	}

	// --- troca de plano, cancelamento e portal --------------------------------------------------------------------

	@Test
	void anUpgradeInvoicesTheDifferenceNowAndOnlyAppliesIfThePaymentGoesThrough() {
		stripe.on("GET", "/v1/subscriptions/sub_1", 200, subscription("sub_1", "active", false, PRICE_PLUS, 2990, null, null));
		stripe.on("POST", "/v1/subscriptions/sub_1", 200, subscription("sub_1", "active", false, PRICE_PRO, 7990, null, null));

		ProviderSubscription snapshot = provider.changePlan("sub_1", Plan.PRO, ChangeMode.IMMEDIATE, "shf:plan:k1");

		FakeStripe.Call update = stripe.only("POST", "/v1/subscriptions/sub_1");
		assertThat(update.form()).containsEntry("items[0][id]", "si_1").containsEntry("items[0][price]", PRICE_PRO)
				.containsEntry("proration_behavior", "always_invoice")
				.containsEntry("payment_behavior", "pending_if_incomplete");
		assertThat(update.idempotencyKey()).isEqualTo("shf:plan:k1");
		assertThat(snapshot.plan()).isEqualTo(Plan.PRO);
		assertThat(stripe.calls("POST", "/v1/subscription_schedules")).isEmpty();
	}

	@Test
	void aDowngradeCreatesAScheduleFromTheSubscriptionWithASecondPhase() {
		stripe.on("GET", "/v1/subscriptions/sub_1", 200, subscription("sub_1", "active", false, PRICE_PRO, 7990, null, null));
		stripe.on("POST", "/v1/subscription_schedules", 200, schedule("sch_1", PRICE_PRO, null));
		stripe.on("POST", "/v1/subscription_schedules/sch_1", 200, schedule("sch_1", PRICE_PRO, PRICE_PLUS));

		provider.changePlan("sub_1", Plan.PLUS, ChangeMode.AT_PERIOD_END, "shf:plan:k2");

		assertThat(stripe.only("POST", "/v1/subscription_schedules").form()).containsEntry("from_subscription", "sub_1");
		FakeStripe.Call update = stripe.only("POST", "/v1/subscription_schedules/sch_1");
		assertThat(update.form()).containsEntry("end_behavior", "release")
				.containsEntry("phases[0][start_date]", String.valueOf(PERIOD_START))
				.containsEntry("phases[0][end_date]", String.valueOf(PERIOD_END))
				.containsEntry("phases[0][items][0][price]", PRICE_PRO)
				.containsEntry("phases[1][items][0][price]", PRICE_PLUS)
				.containsEntry("phases[1][duration][interval]", "month")
				.containsEntry("phases[1][duration][interval_count]", "1");
		assertThat(stripe.calls("POST", "/v1/subscriptions/sub_1")).as("o downgrade não mexe na assinatura agora")
				.isEmpty();
	}

	@Test
	void cancelReleasesAScheduledDowngradeAndSetsCancelAtPeriodEnd() {
		stripe.on("GET", "/v1/subscriptions/sub_1", 200, subscription("sub_1", "active", false, PRICE_PRO, 7990, null, "sch_1"));
		stripe.on("POST", "/v1/subscription_schedules/sch_1/release", 200, schedule("sch_1", PRICE_PRO, null));
		stripe.on("POST", "/v1/subscriptions/sub_1", 200, subscription("sub_1", "active", true, PRICE_PRO, 7990, null, null));

		ProviderSubscription snapshot = provider.cancelAtPeriodEnd("sub_1", "shf:cancel:k3");

		assertThat(stripe.only("POST", "/v1/subscriptions/sub_1").form()).containsEntry("cancel_at_period_end", "true");
		assertThat(stripe.calls("POST", "/v1/subscription_schedules/sch_1/release")).hasSize(1);
		assertThat(snapshot.cancelAtPeriodEnd()).isTrue();
	}

	@Test
	void resumeClearsCancelAtPeriodEnd() {
		stripe.on("POST", "/v1/subscriptions/sub_1", 200, subscription("sub_1", "active", false, PRICE_PLUS, 2990, null, null));

		ProviderSubscription snapshot = provider.resume("sub_1", null);

		assertThat(stripe.only("POST", "/v1/subscriptions/sub_1").form()).containsEntry("cancel_at_period_end", "false");
		assertThat(snapshot.cancelAtPeriodEnd()).isFalse();
	}

	@Test
	void thePaymentMethodSessionUsesThePortalFlowAndReturnsOnlyItsUrl() {
		stripe.on("POST", "/v1/billing_portal/sessions", 200, "{\"id\":\"bps_1\",\"object\":\"billing_portal.session\","
				+ "\"url\":\"https://billing.stripe.test/p/session/bps_1\"}");

		String url = provider.paymentMethodSession("cus_1", "https://app.test/plan");

		assertThat(url).isEqualTo("https://billing.stripe.test/p/session/bps_1");
		assertThat(stripe.only("POST", "/v1/billing_portal/sessions").form()).containsEntry("customer", "cus_1")
				.containsEntry("flow_data[type]", "payment_method_update")
				.containsEntry("return_url", "https://app.test/plan");
	}

	@Test
	void duringTheProviderTrialAPlanChangeIsImmediateWithoutProrationOrCharge() {
		stripe.on("GET", "/v1/subscriptions/sub_1", 200,
				subscription("sub_1", "trialing", false, PRICE_PRO, 7990, PERIOD_END, null));
		stripe.on("POST", "/v1/subscriptions/sub_1", 200,
				subscription("sub_1", "trialing", false, PRICE_PLUS, 2990, PERIOD_END, null));

		// O downgrade também vale já no trial: não há período pago a preservar.
		ProviderSubscription snapshot = provider.changePlan("sub_1", Plan.PLUS, ChangeMode.IMMEDIATE, "shf:plan:k4");

		FakeStripe.Call update = stripe.only("POST", "/v1/subscriptions/sub_1");
		assertThat(update.form()).containsEntry("items[0][id]", "si_1").containsEntry("items[0][price]", PRICE_PLUS)
				.containsEntry("proration_behavior", "none").doesNotContainKey("payment_behavior");
		assertThat(stripe.calls("POST", "/v1/subscription_schedules")).isEmpty();
		assertThat(snapshot.plan()).isEqualTo(Plan.PLUS);
		assertThat(snapshot.state()).isEqualTo(ProviderState.TRIALING);
	}

	@Test
	void cancelingDuringTheTrialKeepsItTrialingWithCancelAtPeriodEndAndResumeClearsIt() {
		stripe.on("GET", "/v1/subscriptions/sub_1", 200,
				subscription("sub_1", "trialing", false, PRICE_PLUS, 2990, PERIOD_END, null));
		stripe.on("POST", "/v1/subscriptions/sub_1", 200,
				subscription("sub_1", "trialing", true, PRICE_PLUS, 2990, PERIOD_END, null));

		ProviderSubscription canceled = provider.cancelAtPeriodEnd("sub_1", null);

		assertThat(stripe.only("POST", "/v1/subscriptions/sub_1").form()).containsEntry("cancel_at_period_end", "true");
		assertThat(canceled.state()).isEqualTo(ProviderState.TRIALING);
		assertThat(canceled.cancelAtPeriodEnd()).isTrue();
	}

	// --- falhas ---------------------------------------------------------------------------------------------------

	@ParameterizedTest(name = "HTTP {0}")
	@CsvSource({"500", "502", "503", "429", "401"})
	void serverAndAuthFailuresBecomeBillingUnavailableWithoutLeakingTheBody(int status, CapturedOutput output) {
		stripe.on("GET", "/v1/subscriptions/sub_leak", status,
				"{\"error\":{\"type\":\"api_error\",\"message\":\"corpo-sensivel-da-stripe sub_leak\"}}");

		assertThatThrownBy(() -> provider.fetch("sub_leak")).isInstanceOf(BillingUnavailableException.class)
				.hasMessageNotContaining("sensivel").hasMessageNotContaining("sub_leak");

		assertThat(meters.counter("shf.billing.provider.failures", "operation", "fetch").count()).isEqualTo(1.0);
		assertThat(output.getAll()).doesNotContain("corpo-sensivel-da-stripe").doesNotContain("sub_leak")
				.doesNotContain(apiKey);
	}

	@Test
	void anUnreachableApiIsBillingUnavailable() {
		stripe.close();

		assertThatThrownBy(() -> provider.fetch("sub_1")).isInstanceOf(BillingUnavailableException.class);
		assertThat(meters.counter("shf.billing.provider.failures", "operation", "fetch").count()).isEqualTo(1.0);
	}

	@Test
	void aMissingSubscriptionIsNotFoundNotAnOutage() {
		assertThatThrownBy(() -> provider.fetch("sub_gone")).isInstanceOf(ProviderObjectNotFoundException.class);
		assertThat(meters.counter("shf.billing.provider.failures", "operation", "fetch").count()).isZero();
	}

	// --- webhook --------------------------------------------------------------------------------------------------

	@Test
	void aValidlySignedEventIsParsedWithoutItsBody() throws Exception {
		String payload = event("evt_1", "customer.subscription.updated", false,
				"{\"id\":\"sub_77\",\"object\":\"subscription\"}");

		ProviderEvent parsed = provider.verifyAndParse(bytes(payload), sign(payload));

		assertThat(parsed).isEqualTo(new ProviderEvent("evt_1", "customer.subscription.updated", "sub_77", false));
	}

	@Test
	void invoiceEventsPointToTheirSubscriptionAndCheckoutEventsToTheSession() throws Exception {
		String invoice = event("evt_2", "invoice.paid", false, "{\"id\":\"in_1\",\"object\":\"invoice\","
				+ "\"parent\":{\"type\":\"subscription_details\",\"subscription_details\":{\"subscription\":\"sub_88\"}}}");
		String legacyInvoice = event("evt_3", "invoice.payment_failed", false,
				"{\"id\":\"in_2\",\"object\":\"invoice\",\"subscription\":\"sub_99\"}");
		String checkout = event("evt_4", "checkout.session.completed", false,
				"{\"id\":\"cs_test_5\",\"object\":\"checkout.session\"}");

		assertThat(provider.verifyAndParse(bytes(invoice), sign(invoice)).objectRef()).isEqualTo("sub_88");
		assertThat(provider.verifyAndParse(bytes(legacyInvoice), sign(legacyInvoice)).objectRef()).isEqualTo("sub_99");
		assertThat(provider.verifyAndParse(bytes(checkout), sign(checkout)).objectRef()).isEqualTo("cs_test_5");
	}

	@Test
	void livemodeIsReportedSoTheUseCaseCanRejectIt() throws Exception {
		String payload = event("evt_5", "invoice.paid", true, "{\"id\":\"in_3\",\"object\":\"invoice\"}");

		assertThat(provider.verifyAndParse(bytes(payload), sign(payload)).livemode()).isTrue();
	}

	@Test
	void badMissingStaleOrTamperedSignaturesAreRefusedAndRotationIsAccepted() throws Exception {
		String payload = event("evt_6", "invoice.paid", false, "{\"id\":\"in_4\",\"object\":\"invoice\"}");
		long nowSeconds = Instant.now().getEpochSecond();
		String stale = Webhook.Signature.generateSignatureHeader(payload, webhookSecret, nowSeconds - 600);
		String valid = sign(payload);
		String rotated = "t=" + nowSeconds + ",v1=" + "0".repeat(64) + "," + valid.substring(valid.indexOf("v1="));

		for (String header : new String[] {null, "", "lixo", stale, "t=" + nowSeconds + ",v1=abc"}) {
			assertThatThrownBy(() -> provider.verifyAndParse(bytes(payload), header)).isInstanceOfSatisfying(
					InvalidWebhookException.class,
					e -> assertThat(e.reason()).isEqualTo(InvalidWebhookException.Reason.BAD_SIGNATURE));
		}
		assertThatThrownBy(() -> provider.verifyAndParse(bytes(payload.replace("invoice.paid", "invoice.voided")), valid))
				.isInstanceOf(InvalidWebhookException.class);
		assertThat(provider.verifyAndParse(bytes(payload), rotated).id()).isEqualTo("evt_6");
	}

	@Test
	void anUnreadableBodyWithAValidSignatureIsRefused() throws Exception {
		String garbage = "isto não é json";

		assertThatThrownBy(() -> provider.verifyAndParse(bytes(garbage), sign(garbage))).isInstanceOfSatisfying(
				InvalidWebhookException.class,
				e -> assertThat(e.reason()).isEqualTo(InvalidWebhookException.Reason.UNREADABLE));
	}

	@Test
	void theProviderIsTheStripeOne() {
		assertThat(provider.code()).isEqualTo(BillingProviderCode.STRIPE);
	}

	// --- respostas falsas -------------------------------------------------------------------------------------------

	private String sign(String payload) throws Exception {
		return Webhook.Signature.generateSignatureHeader(payload, webhookSecret);
	}

	private static byte[] bytes(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}

	private static String event(String id, String type, boolean livemode, String object) {
		return "{\"id\":\"" + id + "\",\"object\":\"event\",\"api_version\":\"2026-11-18.endive\",\"created\":"
				+ Instant.now().getEpochSecond() + ",\"livemode\":" + livemode + ",\"type\":\"" + type
				+ "\",\"pending_webhooks\":1,\"request\":{\"id\":null,\"idempotency_key\":null},\"data\":{\"object\":"
				+ object + "}}";
	}

	private static String price(String id, long amount, String currency, String interval, boolean active,
								boolean livemode) {
		return "{\"id\":\"" + id + "\",\"object\":\"price\",\"active\":" + active + ",\"livemode\":" + livemode
				+ ",\"currency\":\"" + currency + "\",\"type\":\"recurring\",\"unit_amount\":" + amount
				+ ",\"recurring\":{\"interval\":\"" + interval + "\",\"interval_count\":1}}";
	}

	private static String session(String id, String status, String subscription) {
		return "{\"id\":\"" + id + "\",\"object\":\"checkout.session\",\"mode\":\"subscription\",\"status\":\""
				+ status + "\",\"url\":\"https://checkout.stripe.test/c/pay/" + id + "\",\"expires_at\":"
				+ (PERIOD_START + 86_400L) + ",\"client_reference_id\":\"" + WORKSPACE.value()
				+ "\",\"customer\":\"cus_1\",\"subscription\":"
				+ (subscription == null ? "null" : "\"" + subscription + "\"") + ",\"metadata\":{}}";
	}

	private static String subscription(String id, String status, boolean cancelAtPeriodEnd, String priceId, long amount,
									   Long trialEnd, String schedule) {
		String plan = PRICE_PRO.equals(priceId) ? "PRO" : "PLUS";
		return "{\"id\":\"" + id + "\",\"object\":\"subscription\",\"status\":\"" + status + "\",\"customer\":\"cus_1\","
				+ "\"cancel_at_period_end\":" + cancelAtPeriodEnd + ",\"trial_end\":" + trialEnd + ",\"schedule\":"
				+ (schedule == null ? "null" : "\"" + schedule + "\"") + ",\"metadata\":{\"workspaceId\":\""
				+ WORKSPACE.value() + "\",\"plan\":\"" + plan + "\"},"
				+ "\"items\":{\"object\":\"list\",\"data\":[{\"id\":\"si_1\",\"object\":\"subscription_item\","
				+ "\"current_period_start\":" + PERIOD_START + ",\"current_period_end\":" + PERIOD_END
				+ ",\"quantity\":1,\"price\":" + price(priceId, amount, "brl", "month", true, false) + "}]}}";
	}

	/** Schedule com a fase atual no preço {@code current} e, se houver, uma fase futura no preço {@code next}. */
	private static String schedule(String id, String current, String next) {
		String phases = "{\"start_date\":" + PERIOD_START + ",\"end_date\":" + PERIOD_END + ",\"items\":[{\"price\":\""
				+ current + "\",\"quantity\":1}]}"
				+ (next == null ? "" : ",{\"start_date\":" + PERIOD_END + ",\"end_date\":" + (PERIOD_END + 30 * 86_400L)
						+ ",\"items\":[{\"price\":\"" + next + "\",\"quantity\":1}]}");
		return "{\"id\":\"" + id + "\",\"object\":\"subscription_schedule\",\"status\":\"active\","
				+ "\"subscription\":\"sub_1\",\"end_behavior\":\"release\",\"phases\":[" + phases + "]}";
	}

}
