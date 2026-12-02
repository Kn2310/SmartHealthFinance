package com.smarthealthfinance.monetization.domain.service;

import com.smarthealthfinance.monetization.MonetizationFixtures;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import com.smarthealthfinance.monetization.domain.valueobject.InsightsAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionId;
import com.smarthealthfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.Instant;
import java.util.Currency;

import static com.smarthealthfinance.monetization.MonetizationFixtures.USER;
import static com.smarthealthfinance.monetization.MonetizationFixtures.WORKSPACE;
import static com.smarthealthfinance.monetization.MonetizationFixtures.catalog;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Resolução dos entitlements pelas datas (ADR-0046 §2): plano x estado x instante, inclusive as bordas. A tabela é o
 * contrato: passou a data, é Free, mesmo antes do job gravar EXPIRED.
 */
class EntitlementResolverTest {

	private static final PlanCatalog CATALOG = catalog();
	private static final Instant START = Instant.parse("2026-11-01T00:00:00Z");
	private static final Instant END = Instant.parse("2026-11-11T00:00:00Z");
	private static final Instant GRACE = Instant.parse("2026-11-18T00:00:00Z");

	private static Subscription subscription(Plan plan, SubscriptionStatus status) {
		Instant grace = status == SubscriptionStatus.PAST_DUE ? GRACE : null;
		Instant ended = status == SubscriptionStatus.EXPIRED ? END : null;
		return Subscription.restore(SubscriptionId.generate(START), WORKSPACE, plan, status,
				SubscriptionOrigin.PROVIDER, "plans-v1", Money.of("29.90", Currency.getInstance("BRL")), START, END,
				grace, status == SubscriptionStatus.CANCELED, null, ended, USER, START, START, 0);
	}

	@ParameterizedTest(name = "{0} {1} em {2} => {3}")
	@CsvSource({
			// plano, estado, instante, plano efetivo
			"PLUS, TRIALING, 2026-11-10T23:59:59Z, PLUS",
			"PLUS, TRIALING, 2026-11-11T00:00:00Z, FREE",
			"PLUS, TRIALING, 2026-11-30T00:00:00Z, FREE",
			"PLUS, ACTIVE,   2026-11-10T23:59:59Z, PLUS",
			"PLUS, ACTIVE,   2027-06-01T00:00:00Z, PLUS",
			"PRO,  ACTIVE,   2026-11-12T00:00:00Z, PRO",
			"PRO,  ACTIVE,   2027-06-01T00:00:00Z, PRO",
			"PLUS, CANCELED, 2026-11-10T23:59:59Z, PLUS",
			"PLUS, CANCELED, 2026-11-11T00:00:00Z, FREE",
			"PRO,  CANCELED, 2026-11-10T23:59:59Z, PRO",
			"PRO,  CANCELED, 2026-11-11T00:00:00Z, FREE",
			// a carência vale até graceEndsAt, não até o fim do ciclo
			"PLUS, PAST_DUE, 2026-11-12T00:00:00Z, PLUS",
			"PLUS, PAST_DUE, 2026-11-17T23:59:59Z, PLUS",
			"PLUS, PAST_DUE, 2026-11-18T00:00:00Z, FREE",
			"PRO,  PAST_DUE, 2026-11-17T23:59:59Z, PRO",
			"PRO,  PAST_DUE, 2026-11-18T00:00:00Z, FREE",
			"PLUS, EXPIRED,  2026-11-05T00:00:00Z, FREE",
			"PRO,  EXPIRED,  2026-11-05T00:00:00Z, FREE"})
	void effectivePlanFollowsTheDates(Plan plan, SubscriptionStatus status, Instant now, Plan expected) {
		Entitlements entitlements = EntitlementResolver.resolve(CATALOG, subscription(plan, status), now);

		assertThat(entitlements.plan()).isEqualTo(expected);
		assertThat(entitlements.status()).isEqualTo(expected == Plan.FREE ? null : status);
		assertThat(entitlements.hasCopilot()).isEqualTo(expected != Plan.FREE);
		assertThat(entitlements.insights().full()).isEqualTo(expected != Plan.FREE);
	}

	@Test
	void noSubscriptionIsFreeWithTheApprovedLimits() {
		Entitlements free = EntitlementResolver.resolve(CATALOG, null, START);

		assertThat(free.plan()).isEqualTo(Plan.FREE);
		assertThat(free.status()).isNull();
		assertThat(free.copilot()).isNull();
		assertThat(free.insights()).isEqualTo(InsightsAllowance.limited(3, 1));
		assertThat(free.openFinance()).isFalse();
		assertThat(free.catalogVersion()).isEqualTo("plans-v1");
		assertThat(free.provisional()).isTrue();
	}

	@Test
	void plusAndProCarryTheApprovedLimits() {
		Entitlements plus = EntitlementResolver.resolve(CATALOG, subscription(Plan.PLUS, SubscriptionStatus.ACTIVE),
				START);
		Entitlements pro = EntitlementResolver.resolve(CATALOG, subscription(Plan.PRO, SubscriptionStatus.ACTIVE),
				START);

		assertThat(plus.copilot()).isEqualTo(new CopilotAllowance(10, 100, 1_000_000, 3));
		assertThat(pro.copilot()).isEqualTo(new CopilotAllowance(50, 500, 5_000_000, 6));
		assertThat(plus.insights()).isEqualTo(InsightsAllowance.unlimited());
		assertThat(pro.openFinance()).as("reservado: falso em todos os planos").isFalse();
	}

	@Test
	void theTrialUsesTheSameLimitsAsPlus() {
		Subscription trial = MonetizationFixtures.trial();

		Entitlements entitlements = EntitlementResolver.resolve(CATALOG, trial,
				trial.currentPeriodStart().plus(Duration.ofDays(9)));

		assertThat(entitlements.plan()).isEqualTo(Plan.PLUS);
		assertThat(entitlements.status()).isEqualTo(SubscriptionStatus.TRIALING);
		assertThat(entitlements.copilot()).isEqualTo(new CopilotAllowance(10, 100, 1_000_000, 3));
	}

}
