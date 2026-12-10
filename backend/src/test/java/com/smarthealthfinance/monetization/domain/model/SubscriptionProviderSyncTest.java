package com.smarthealthfinance.monetization.domain.model;

import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.exception.InvalidSubscriptionTransitionException;
import com.smarthealthfinance.monetization.domain.valueobject.ProviderTerms;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionChange;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionId;
import com.smarthealthfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Currency;
import java.util.stream.Stream;

import static com.smarthealthfinance.monetization.MonetizationFixtures.T0;
import static com.smarthealthfinance.monetization.MonetizationFixtures.USER;
import static com.smarthealthfinance.monetization.MonetizationFixtures.WORKSPACE;
import static com.smarthealthfinance.monetization.MonetizationFixtures.trial;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A assinatura do provedor (ADR-0047 §4, §5.2): nascimento, aplicação do que o provedor diz e conversão do trial. */
class SubscriptionProviderSyncTest {

	private static final Money PLUS = Money.of("29.90", Currency.getInstance("BRL"));
	private static final Money PRO = Money.of("79.90", Currency.getInstance("BRL"));
	private static final Instant END = T0.plus(Duration.ofDays(30));
	private static final Instant NOW = T0.plus(Duration.ofDays(1));

	private static ProviderTerms terms(SubscriptionStatus status, Plan plan, boolean cancel, Plan pending) {
		return new ProviderTerms(status, plan, T0, END, cancel, pending, plan == Plan.PRO ? PRO : PLUS);
	}

	private static Subscription started(SubscriptionStatus status, Plan plan) {
		return Subscription.startFromProvider(SubscriptionId.generate(T0), WORKSPACE, USER,
				BillingProviderCode.STRIPE, "sub_1", "cus_1", terms(status, plan, false, null), "plans-v1", T0);
	}

	@Test
	void aProviderSubscriptionStartsTrialingOrActiveWithTheProviderRefs() {
		Subscription trialing = started(SubscriptionStatus.TRIALING, Plan.PRO);

		assertThat(trialing.origin()).isEqualTo(SubscriptionOrigin.PROVIDER);
		assertThat(trialing.status()).isEqualTo(SubscriptionStatus.TRIALING);
		assertThat(trialing.plan()).isEqualTo(Plan.PRO);
		assertThat(trialing.price()).contains(PRO);
		assertThat(trialing.provider()).contains(BillingProviderCode.STRIPE);
		assertThat(trialing.providerSubscriptionId()).contains("sub_1");
		assertThat(trialing.providerCustomerId()).contains("cus_1");
		assertThat(started(SubscriptionStatus.ACTIVE, Plan.PLUS).status()).isEqualTo(SubscriptionStatus.ACTIVE);

		assertThatThrownBy(() -> started(SubscriptionStatus.PAST_DUE, Plan.PLUS))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theTrialAndSupportRowsHaveNoProvider() {
		assertThat(trial().provider()).isEmpty();
		assertThat(trial().providerSubscriptionId()).isEmpty();
	}

	@Test
	void convertingTheTrialEndsItBeforeItsDeadline() {
		Subscription trial = trial();

		assertThat(trial.convertTrial(NOW)).isTrue();

		assertThat(trial.status()).isEqualTo(SubscriptionStatus.EXPIRED);
		assertThat(trial.endedAt()).contains(NOW);
		assertThat(trial.origin()).isEqualTo(SubscriptionOrigin.TRIAL);
		assertThat(trial.convertTrial(NOW)).as("idempotente").isFalse();
	}

	@Test
	void onlyARunningTrialConverts() {
		assertThatThrownBy(() -> started(SubscriptionStatus.ACTIVE, Plan.PLUS).convertTrial(NOW))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
	}

	@Test
	void theFirstFailureOpensSevenDaysOfGraceAndLaterSyncsKeepThem() {
		Subscription row = started(SubscriptionStatus.ACTIVE, Plan.PLUS);

		SubscriptionChange failed = row.syncWithProvider(terms(SubscriptionStatus.PAST_DUE, Plan.PLUS, false, null),
				NOW);

		assertThat(failed.changed()).isTrue();
		assertThat(failed.previousStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
		assertThat(row.status()).isEqualTo(SubscriptionStatus.PAST_DUE);
		assertThat(row.graceEndsAt()).contains(NOW.plus(Duration.ofDays(7)));

		SubscriptionChange again = row.syncWithProvider(terms(SubscriptionStatus.PAST_DUE, Plan.PLUS, false, null),
				NOW.plus(Duration.ofDays(2)));
		assertThat(again.changed()).as("a carência não é renovada por outra falha").isFalse();
		assertThat(row.graceEndsAt()).contains(NOW.plus(Duration.ofDays(7)));

		row.syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, null), NOW.plus(Duration.ofDays(3)));
		assertThat(row.status()).isEqualTo(SubscriptionStatus.ACTIVE);
		assertThat(row.graceEndsAt()).isEmpty();
	}

	@Test
	void applyingTheSameSnapshotTwiceChangesNothing() {
		Subscription row = started(SubscriptionStatus.ACTIVE, Plan.PRO);
		ProviderTerms same = terms(SubscriptionStatus.ACTIVE, Plan.PRO, false, null);

		SubscriptionChange change = row.syncWithProvider(same, NOW);

		assertThat(change.changed()).isFalse();
		assertThat(row.updatedAt()).isEqualTo(T0);
	}

	@Test
	void trialingBecomesActiveWhenTheFirstInvoiceIsPaid() {
		Subscription row = started(SubscriptionStatus.TRIALING, Plan.PLUS);

		row.syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, null), NOW);

		assertThat(row.status()).isEqualTo(SubscriptionStatus.ACTIVE);
	}

	@Test
	void jumpsTheLifecycleDoesNotHaveAreRefusedAndDecomposedThroughActive() {
		Subscription trialing = started(SubscriptionStatus.TRIALING, Plan.PLUS);
		assertThat(trialing.stepsTo(SubscriptionStatus.PAST_DUE)).containsExactly(SubscriptionStatus.ACTIVE);
		assertThatThrownBy(() -> trialing.syncWithProvider(terms(SubscriptionStatus.PAST_DUE, Plan.PLUS, false, null), NOW))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
		assertThat(trialing.status()).isEqualTo(SubscriptionStatus.TRIALING);

		Subscription pastDue = started(SubscriptionStatus.ACTIVE, Plan.PLUS);
		pastDue.syncWithProvider(terms(SubscriptionStatus.PAST_DUE, Plan.PLUS, false, null), NOW);
		assertThat(pastDue.stepsTo(SubscriptionStatus.CANCELED)).containsExactly(SubscriptionStatus.ACTIVE);
		assertThatThrownBy(() -> pastDue.syncWithProvider(terms(SubscriptionStatus.CANCELED, Plan.PLUS, true, null), NOW))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
		pastDue.syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, null), NOW);
		pastDue.syncWithProvider(terms(SubscriptionStatus.CANCELED, Plan.PLUS, true, null), NOW);
		assertThat(pastDue.status()).isEqualTo(SubscriptionStatus.CANCELED);
		assertThat(pastDue.graceEndsAt()).isEmpty();
		assertThat(pastDue.cancelAtPeriodEnd()).isTrue();
		assertThat(started(SubscriptionStatus.ACTIVE, Plan.PLUS).stepsTo(SubscriptionStatus.PAST_DUE)).isEmpty();
	}

	@Test
	void cancelingDuringTheTrialAndResumingGoesBackToTrialing() {
		Subscription row = started(SubscriptionStatus.TRIALING, Plan.PLUS);

		row.syncWithProvider(terms(SubscriptionStatus.CANCELED, Plan.PLUS, true, null), NOW);
		assertThat(row.status()).isEqualTo(SubscriptionStatus.CANCELED);
		assertThat(row.cancelAtPeriodEnd()).isTrue();
		assertThat(row.deadline()).contains(END);

		row.syncWithProvider(terms(SubscriptionStatus.TRIALING, Plan.PLUS, false, null), NOW);
		assertThat(row.status()).isEqualTo(SubscriptionStatus.TRIALING);
		assertThat(row.cancelAtPeriodEnd()).isFalse();
	}

	// --- tabela completa de transições (from, to) vindas do provedor ----------------------------------------------

	private enum Expected { SAME, DIRECT, STEPS, REFUSED, TERMINAL }

	private static Expected expected(SubscriptionStatus from, SubscriptionStatus to) {
		if (from == SubscriptionStatus.EXPIRED) {
			return Expected.TERMINAL;
		}
		if (from == to || to == SubscriptionStatus.EXPIRED) {
			return Expected.SAME;
		}
		return switch (from) {
			case TRIALING -> switch (to) {
				case ACTIVE, CANCELED -> Expected.DIRECT;
				case PAST_DUE -> Expected.STEPS;
				default -> Expected.REFUSED;
			};
			case ACTIVE -> switch (to) {
				case PAST_DUE, CANCELED -> Expected.DIRECT;
				default -> Expected.REFUSED;
			};
			case PAST_DUE -> switch (to) {
				case ACTIVE -> Expected.DIRECT;
				case CANCELED -> Expected.STEPS;
				default -> Expected.REFUSED;
			};
			case CANCELED -> switch (to) {
				case ACTIVE, TRIALING -> Expected.DIRECT;
				case PAST_DUE -> Expected.STEPS;
				default -> Expected.REFUSED;
			};
			case EXPIRED -> Expected.TERMINAL;
		};
	}

	private static Subscription inStatus(SubscriptionStatus status) {
		boolean pastDue = status == SubscriptionStatus.PAST_DUE;
		boolean expired = status == SubscriptionStatus.EXPIRED;
		return Subscription.restore(SubscriptionId.generate(T0), WORKSPACE, Plan.PLUS, status,
				SubscriptionOrigin.PROVIDER, "plans-v1", PLUS, T0, END, pastDue ? NOW.plus(Duration.ofDays(7)) : null,
				status == SubscriptionStatus.CANCELED, null, expired ? NOW : null, USER, T0, T0, 0,
				BillingProviderCode.SIMULATED, "sub_x", "cus_x");
	}

	@ParameterizedTest(name = "{0} -> {1}")
	@MethodSource("everyPair")
	void everyStatusPairFromTheProviderIsDirectDecomposedRefusedOrTerminal(SubscriptionStatus from, SubscriptionStatus to) {
		Subscription row = inStatus(from);
		ProviderTerms target = terms(to, Plan.PLUS, to == SubscriptionStatus.CANCELED, null);

		switch (expected(from, to)) {
			case SAME, DIRECT -> {
				assertThat(row.stepsTo(to)).isEmpty();
				row.syncWithProvider(target, NOW);
				assertThat(row.status()).isEqualTo(to);
			}
			case STEPS -> {
				assertThat(row.stepsTo(to)).containsExactly(SubscriptionStatus.ACTIVE);
				assertThatThrownBy(() -> row.syncWithProvider(target, NOW))
						.isInstanceOf(InvalidSubscriptionTransitionException.class);
				assertThat(row.status()).isEqualTo(from);
				row.syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, null), NOW);
				row.syncWithProvider(target, NOW);
				assertThat(row.status()).isEqualTo(to);
			}
			case REFUSED -> {
				assertThat(row.stepsTo(to)).isEmpty();
				assertThatThrownBy(() -> row.syncWithProvider(target, NOW))
						.isInstanceOf(InvalidSubscriptionTransitionException.class);
				assertThat(row.status()).isEqualTo(from);
			}
			case TERMINAL -> {
				assertThat(row.syncWithProvider(target, NOW).changed()).isFalse();
				assertThat(row.status()).isEqualTo(SubscriptionStatus.EXPIRED);
			}
		}
	}

	static Stream<Arguments> everyPair() {
		return Arrays.stream(SubscriptionStatus.values()).flatMap(from -> Arrays.stream(SubscriptionStatus.values())
				.map(to -> Arguments.of(from, to)));
	}

	@Test
	void anOlderSnapshotNeverRegressesARenewedCycle() {
		Subscription row = started(SubscriptionStatus.ACTIVE, Plan.PRO);
		Instant renewedEnd = END.plus(Duration.ofDays(30));
		row.syncWithProvider(new ProviderTerms(SubscriptionStatus.ACTIVE, Plan.PRO, END, renewedEnd, false, null, PRO),
				NOW);

		// O fetch do job foi feito antes da renovação e só é aplicado agora: ciclo e estado antigos.
		SubscriptionChange stale = row.syncWithProvider(
				new ProviderTerms(SubscriptionStatus.PAST_DUE, Plan.PLUS, T0, END, false, null, PLUS), NOW.plusSeconds(5));

		assertThat(stale.changed()).isFalse();
		assertThat(row.status()).isEqualTo(SubscriptionStatus.ACTIVE);
		assertThat(row.plan()).isEqualTo(Plan.PRO);
		assertThat(row.currentPeriodEnd()).isEqualTo(renewedEnd);
	}

	@Test
	void legitimateChangesInTheSameCycleAreStillApplied() {
		Subscription row = started(SubscriptionStatus.TRIALING, Plan.PRO);

		// Troca de plano no trial, cancelamento e retomada mantêm o fim do ciclo: valem.
		row.syncWithProvider(terms(SubscriptionStatus.TRIALING, Plan.PLUS, false, null), NOW);
		assertThat(row.plan()).isEqualTo(Plan.PLUS);
		row.syncWithProvider(terms(SubscriptionStatus.CANCELED, Plan.PLUS, true, null), NOW);
		assertThat(row.status()).isEqualTo(SubscriptionStatus.CANCELED);
	}

	@Test
	void goingBackToTrialingOnlyExistsFromACanceledTrial() {
		Subscription row = started(SubscriptionStatus.ACTIVE, Plan.PLUS);

		assertThatThrownBy(() -> row.syncWithProvider(terms(SubscriptionStatus.TRIALING, Plan.PLUS, false, null), NOW))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
	}

	@Test
	void theEndAtTheProviderExpiresRightAwayAndExpiredIsTerminal() {
		Subscription row = started(SubscriptionStatus.ACTIVE, Plan.PLUS);

		SubscriptionChange ended = row.syncWithProvider(terms(SubscriptionStatus.EXPIRED, Plan.PLUS, false, null),
				NOW);

		assertThat(ended.changed()).isTrue();
		assertThat(row.status()).isEqualTo(SubscriptionStatus.EXPIRED);
		assertThat(row.endedAt()).contains(NOW);
		assertThat(row.syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, null), NOW).changed())
				.as("EXPIRED é terminal").isFalse();
		assertThat(row.status()).isEqualTo(SubscriptionStatus.EXPIRED);
	}

	@Test
	void scheduledDowngradeAndItsApplicationAtRenewal() {
		Subscription row = started(SubscriptionStatus.ACTIVE, Plan.PRO);

		row.syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PRO, false, Plan.PLUS), NOW);
		assertThat(row.pendingPlan()).contains(Plan.PLUS);
		assertThat(row.plan()).isEqualTo(Plan.PRO);

		row.syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, null), END);
		assertThat(row.plan()).isEqualTo(Plan.PLUS);
		assertThat(row.pendingPlan()).isEmpty();
		assertThat(row.price()).contains(PLUS);
	}

	@Test
	void cancelingDropsTheScheduledDowngrade() {
		Subscription row = started(SubscriptionStatus.ACTIVE, Plan.PRO);
		row.syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PRO, false, Plan.PLUS), NOW);

		row.syncWithProvider(terms(SubscriptionStatus.CANCELED, Plan.PRO, true, Plan.PLUS), NOW);

		assertThat(row.status()).isEqualTo(SubscriptionStatus.CANCELED);
		assertThat(row.pendingPlan()).isEmpty();
	}

	@Test
	void invalidTermsAreRejectedWithoutChangingTheRow() {
		Subscription row = started(SubscriptionStatus.ACTIVE, Plan.PLUS);

		assertThatThrownBy(() -> row.syncWithProvider(
				new ProviderTerms(SubscriptionStatus.ACTIVE, Plan.PLUS, END, T0, false, null, PLUS), NOW))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> row.syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, Plan.PLUS), NOW))
				.as("só o Pro agenda o downgrade para o Plus").isInstanceOf(IllegalArgumentException.class);
		assertThat(row.status()).isEqualTo(SubscriptionStatus.ACTIVE);
		assertThat(row.plan()).isEqualTo(Plan.PLUS);
	}

	@Test
	void onlyProviderRowsSyncWithTheProvider() {
		assertThatThrownBy(() -> trial().syncWithProvider(terms(SubscriptionStatus.ACTIVE, Plan.PLUS, false, null), NOW))
				.isInstanceOf(InvalidSubscriptionTransitionException.class);
	}

}
