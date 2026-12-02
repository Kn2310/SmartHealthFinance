package com.smarthealthfinance.monetization.domain.model;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.exception.InvalidSubscriptionTransitionException;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionId;
import com.smarthealthfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Currency;

import static com.smarthealthfinance.monetization.MonetizationFixtures.T0;
import static com.smarthealthfinance.monetization.MonetizationFixtures.USER;
import static com.smarthealthfinance.monetization.MonetizationFixtures.WORKSPACE;
import static com.smarthealthfinance.monetization.MonetizationFixtures.trial;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Ciclo de vida da assinatura (ADR-0045 §5): transições válidas, inválidas e idempotentes. */
class SubscriptionTest {

	private static final Currency BRL = Currency.getInstance("BRL");
	private static final Money PLUS_PRICE = Money.of("29.90", BRL);
	private static final Money PRO_PRICE = Money.of("79.90", BRL);
	private static final Instant LATER = T0.plus(Duration.ofDays(3));
	private static final Instant PERIOD_END = T0.plus(Duration.ofDays(40));

	private static Subscription active(Plan plan) {
		return Subscription.restore(SubscriptionId.generate(T0), WORKSPACE, plan, SubscriptionStatus.ACTIVE,
				SubscriptionOrigin.PROVIDER, "plans-v1", plan == Plan.PRO ? PRO_PRICE : PLUS_PRICE, T0, PERIOD_END,
				null, false, null, null, USER, T0, T0, 3);
	}

	@Test
	void trialStartsAsPlusForTenDaysWithoutPrice() {
		Subscription trial = trial();

		assertThat(trial.plan()).isEqualTo(Plan.PLUS);
		assertThat(trial.status()).isEqualTo(SubscriptionStatus.TRIALING);
		assertThat(trial.origin()).isEqualTo(SubscriptionOrigin.TRIAL);
		assertThat(trial.price()).isEmpty();
		assertThat(trial.currentPeriodEnd()).isEqualTo(T0.plus(Duration.ofDays(10)));
		assertThat(trial.version()).isZero();
		assertThat(trial.id().value().version()).isEqualTo(7);
	}

	@Test
	void freeCannotBeASubscription() {
		assertThatThrownBy(() -> Subscription.startTrial(SubscriptionId.generate(T0), WORKSPACE, USER, Plan.FREE,
				"plans-v1", 10, T0)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void trialActivatesWithTheContractedCycleAndPrice() {
		Subscription subscription = trial();

		assertThat(subscription.activate(LATER, PERIOD_END, PLUS_PRICE, LATER)).isTrue();

		assertThat(subscription.status()).isEqualTo(SubscriptionStatus.ACTIVE);
		assertThat(subscription.origin()).as("a origem não muda").isEqualTo(SubscriptionOrigin.TRIAL);
		assertThat(subscription.price()).contains(PLUS_PRICE);
		assertThat(subscription.currentPeriodEnd()).isEqualTo(PERIOD_END);
		assertThat(subscription.activate(LATER, PERIOD_END, PLUS_PRICE, LATER)).as("idempotente").isFalse();
	}

	@Test
	void activeGoesPastDueWithGraceAndPaysBack() {
		Subscription subscription = active(Plan.PLUS);
		Instant grace = LATER.plus(Duration.ofDays(7));

		assertThat(subscription.markPastDue(grace, LATER)).isTrue();
		assertThat(subscription.status()).isEqualTo(SubscriptionStatus.PAST_DUE);
		assertThat(subscription.graceEndsAt()).contains(grace);
		assertThat(subscription.markPastDue(grace, LATER)).isFalse();

		subscription.renew(LATER, PERIOD_END.plus(Duration.ofDays(30)), LATER);
		assertThat(subscription.status()).isEqualTo(SubscriptionStatus.ACTIVE);
		assertThat(subscription.graceEndsAt()).isEmpty();
	}

	@Test
	void pastDueNeverGoesStraightToCanceled() {
		Subscription subscription = active(Plan.PLUS);
		subscription.markPastDue(LATER.plus(Duration.ofDays(7)), LATER);

		assertThatThrownBy(() -> subscription.cancel(LATER)).isInstanceOf(InvalidSubscriptionTransitionException.class);
		assertThat(subscription.status()).isEqualTo(SubscriptionStatus.PAST_DUE);
	}

	@Test
	void activeCancelsAndCanReactivateBeforeTheEndOnly() {
		Subscription subscription = active(Plan.PLUS);

		assertThat(subscription.cancel(LATER)).isTrue();
		assertThat(subscription.status()).isEqualTo(SubscriptionStatus.CANCELED);
		assertThat(subscription.cancelAtPeriodEnd()).isTrue();
		assertThat(subscription.cancel(LATER)).isFalse();

		assertThat(subscription.reactivate(LATER)).isTrue();
		assertThat(subscription.status()).isEqualTo(SubscriptionStatus.ACTIVE);
		assertThat(subscription.cancelAtPeriodEnd()).isFalse();

		subscription.cancel(LATER);
		assertThatThrownBy(() -> subscription.reactivate(PERIOD_END))
				.as("depois do fim do ciclo não reativa")
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
	}

	@Test
	void expiryOnlyAfterTheDeadlineForTrialCanceledAndPastDue() {
		Subscription trial = trial();
		assertThatThrownBy(() -> trial.expire(T0.plus(Duration.ofDays(10)).minusSeconds(1)))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
		assertThat(trial.expire(T0.plus(Duration.ofDays(10)))).as("a borda conta como vencida").isTrue();
		assertThat(trial.status()).isEqualTo(SubscriptionStatus.EXPIRED);
		assertThat(trial.endedAt()).contains(T0.plus(Duration.ofDays(10)));
		assertThat(trial.expire(PERIOD_END)).as("idempotente").isFalse();

		Subscription canceled = active(Plan.PLUS);
		canceled.cancel(LATER);
		assertThat(canceled.expire(PERIOD_END)).isTrue();

		Subscription pastDue = active(Plan.PRO);
		Instant grace = LATER.plus(Duration.ofDays(7));
		pastDue.markPastDue(grace, LATER);
		assertThatThrownBy(() -> pastDue.expire(grace.minusSeconds(1)))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
		assertThat(pastDue.expire(grace)).isTrue();
		assertThat(pastDue.graceEndsAt()).isEmpty();
	}

	@Test
	void activeNeverExpiresByDate() {
		assertThatThrownBy(() -> active(Plan.PLUS).expire(PERIOD_END.plus(Duration.ofDays(365))))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
	}

	@Test
	void expiredIsTerminal() {
		Subscription trial = trial();
		trial.expire(T0.plus(Duration.ofDays(11)));

		assertThatThrownBy(() -> trial.activate(LATER, PERIOD_END, PLUS_PRICE, LATER))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
		assertThatThrownBy(() -> trial.cancel(LATER)).isInstanceOf(InvalidSubscriptionTransitionException.class);
		assertThatThrownBy(() -> trial.markPastDue(PERIOD_END, LATER))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
		assertThatThrownBy(() -> trial.renew(LATER, PERIOD_END, LATER))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
	}

	@Test
	void downgradeIsScheduledForProAndAppliedAtRenewal() {
		Subscription pro = active(Plan.PRO);

		assertThat(pro.scheduleDowngrade(Plan.PLUS, LATER)).isTrue();
		assertThat(pro.pendingPlan()).contains(Plan.PLUS);
		assertThat(pro.plan()).as("o plano atual vale até o fim do ciclo").isEqualTo(Plan.PRO);
		assertThat(pro.scheduleDowngrade(Plan.PLUS, LATER)).isFalse();

		pro.renew(PERIOD_END, PERIOD_END.plus(Duration.ofDays(30)), PERIOD_END);
		assertThat(pro.plan()).isEqualTo(Plan.PLUS);
		assertThat(pro.pendingPlan()).isEmpty();
	}

	@Test
	void downgradeIsOnlyProToPlusWhileActive() {
		assertThatThrownBy(() -> active(Plan.PLUS).scheduleDowngrade(Plan.PLUS, LATER))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
		assertThatThrownBy(() -> trial().scheduleDowngrade(Plan.PLUS, LATER))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
		Subscription pro = active(Plan.PRO);
		pro.scheduleDowngrade(Plan.PLUS, LATER);
		assertThat(pro.clearPendingPlan(LATER)).isTrue();
		assertThat(pro.clearPendingPlan(LATER)).isFalse();
	}

	@Test
	void cancelingDropsTheScheduledDowngrade() {
		Subscription pro = active(Plan.PRO);
		pro.scheduleDowngrade(Plan.PLUS, LATER);

		pro.cancel(LATER);

		assertThat(pro.pendingPlan()).isEmpty();
	}

	@Test
	void restoreRejectsInconsistentState() {
		assertThatThrownBy(() -> Subscription.restore(SubscriptionId.generate(T0), WORKSPACE, Plan.PLUS,
				SubscriptionStatus.PAST_DUE, SubscriptionOrigin.PROVIDER, "plans-v1", PLUS_PRICE, T0, PERIOD_END, null,
				false, null, null, USER, T0, T0, 0)).as("PAST_DUE sem carência")
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Subscription.restore(SubscriptionId.generate(T0), WORKSPACE, Plan.PLUS,
				SubscriptionStatus.ACTIVE, SubscriptionOrigin.PROVIDER, "plans-v1", PLUS_PRICE, PERIOD_END, T0, null,
				false, null, null, USER, T0, T0, 0)).as("fim antes do início")
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Subscription.restore(SubscriptionId.generate(T0), WORKSPACE, Plan.PLUS,
				SubscriptionStatus.ACTIVE, SubscriptionOrigin.PROVIDER, "plans-v1", PLUS_PRICE, T0, PERIOD_END, null,
				false, Plan.PLUS, null, USER, T0, T0, 0)).as("downgrade só do Pro")
				.isInstanceOf(IllegalArgumentException.class);
	}

}
