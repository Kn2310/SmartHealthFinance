package com.smarthealthfinance.monetization.domain.service;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.valueobject.ProviderTerms;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionChange;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionId;
import com.smarthealthfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Currency;

import static com.smarthealthfinance.monetization.MonetizationFixtures.T0;
import static com.smarthealthfinance.monetization.MonetizationFixtures.USER;
import static com.smarthealthfinance.monetization.MonetizationFixtures.WORKSPACE;
import static org.assertj.core.api.Assertions.assertThat;

/** A causa deduzida do antes e do depois de uma mudança do provedor (ADR-0047 §9). */
class SubscriptionCausesTest {

	private static final Money PLUS = Money.of("29.90", Currency.getInstance("BRL"));
	private static final Money PRO = Money.of("79.90", Currency.getInstance("BRL"));
	private static final Instant END = T0.plus(Duration.ofDays(30));

	private static Subscription provider(SubscriptionStatus status, Plan plan, Plan pending) {
		boolean pastDue = status == SubscriptionStatus.PAST_DUE;
		return Subscription.restore(SubscriptionId.generate(T0), WORKSPACE, plan, status, SubscriptionOrigin.PROVIDER,
				"plans-v1", plan == Plan.PRO ? PRO : PLUS, T0, END, pastDue ? END : null,
				status == SubscriptionStatus.CANCELED, pending, null, USER, T0, T0, 0,
				com.smarthealthfinance.monetization.domain.enums.BillingProviderCode.SIMULATED, "sub_x", "cus_x");
	}

	private static SubscriptionCause cause(Subscription row, ProviderTerms terms) {
		SubscriptionChange change = row.syncWithProvider(terms, T0.plusSeconds(60));
		assertThat(change.changed()).isTrue();
		return SubscriptionCauses.forProviderChange(change, row);
	}

	private static ProviderTerms terms(SubscriptionStatus status, Plan plan, boolean cancel, Plan pending) {
		return new ProviderTerms(status, plan, T0, END, cancel, pending, plan == Plan.PRO ? PRO : PLUS);
	}

	@Test
	void failedPaymentThenRecovery() {
		Subscription row = provider(SubscriptionStatus.ACTIVE, Plan.PLUS, null);

		assertThat(cause(row, terms(SubscriptionStatus.PAST_DUE, Plan.PLUS, false, null)))
				.isEqualTo(SubscriptionCause.PAYMENT_FAILED);
		assertThat(cause(row, terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, null)))
				.isEqualTo(SubscriptionCause.PAYMENT_RECOVERED);
	}

	@Test
	void cancelAndResume() {
		Subscription row = provider(SubscriptionStatus.ACTIVE, Plan.PLUS, null);

		assertThat(cause(row, terms(SubscriptionStatus.CANCELED, Plan.PLUS, true, null)))
				.isEqualTo(SubscriptionCause.CANCEL_REQUESTED);
		assertThat(cause(row, terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, null)))
				.isEqualTo(SubscriptionCause.RESUMED);
	}

	@Test
	void aCancellationIsNeverReportedAsRecoveredPayment() {
		Subscription canceled = provider(SubscriptionStatus.CANCELED, Plan.PLUS, null);
		SubscriptionChange fromPastDue = new SubscriptionChange(true, SubscriptionStatus.PAST_DUE, Plan.PLUS, null);

		assertThat(SubscriptionCauses.forProviderChange(fromPastDue, canceled))
				.isEqualTo(SubscriptionCause.CANCEL_REQUESTED);
	}

	@Test
	void resumingACanceledTrialIsResumed() {
		Subscription row = provider(SubscriptionStatus.TRIALING, Plan.PLUS, null);
		SubscriptionChange fromCanceled = new SubscriptionChange(true, SubscriptionStatus.CANCELED, Plan.PLUS, null);

		assertThat(SubscriptionCauses.forProviderChange(fromCanceled, row)).isEqualTo(SubscriptionCause.RESUMED);
	}

	@Test
	void upgradeAndScheduledDowngrade() {
		Subscription plus = provider(SubscriptionStatus.ACTIVE, Plan.PLUS, null);
		assertThat(cause(plus, terms(SubscriptionStatus.ACTIVE, Plan.PRO, false, null)))
				.isEqualTo(SubscriptionCause.PLAN_CHANGED);

		assertThat(cause(plus, terms(SubscriptionStatus.ACTIVE, Plan.PRO, false, Plan.PLUS)))
				.isEqualTo(SubscriptionCause.DOWNGRADE_SCHEDULED);
	}

	@Test
	void endAtTheProviderIsTheGenericProviderCause() {
		Subscription row = provider(SubscriptionStatus.CANCELED, Plan.PLUS, null);

		assertThat(cause(row, terms(SubscriptionStatus.EXPIRED, Plan.PLUS, true, null)))
				.isEqualTo(SubscriptionCause.PROVIDER);
	}

}
