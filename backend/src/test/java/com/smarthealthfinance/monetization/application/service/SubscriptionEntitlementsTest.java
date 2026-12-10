package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.exception.CatalogVersionMismatchException;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.smarthealthfinance.monetization.MonetizationFixtures.T0;
import static com.smarthealthfinance.monetization.MonetizationFixtures.WORKSPACE;
import static com.smarthealthfinance.monetization.MonetizationFixtures.catalog;
import static com.smarthealthfinance.monetization.MonetizationFixtures.trial;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A flag de transição (ADR-0046 §12): desligada, o Free implícito recebe os entitlements do Plus. */
class SubscriptionEntitlementsTest {

	private Subscription stored;

	private final SubscriptionRepository repository = new SubscriptionRepository() {
		@Override
		public Optional<Subscription> findCurrent(WorkspaceId workspaceId) {
			return workspaceId.equals(WORKSPACE) ? Optional.ofNullable(stored) : Optional.empty();
		}

		@Override
		public Optional<Subscription> findCurrentForUpdate(WorkspaceId workspaceId) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Optional<Subscription> findByProviderRefForUpdate(String providerSubscriptionId) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<Subscription> findReconcilable(BillingProviderCode provider, UUID afterId, int limit) {
			throw new UnsupportedOperationException();
		}

		@Override
		public boolean trialUsed(WorkspaceId workspaceId) {
			return false;
		}

		@Override
		public boolean addIfAbsent(Subscription subscription) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void save(Subscription subscription) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<Subscription> findDue(Instant now, int limit) {
			throw new UnsupportedOperationException();
		}
	};

	private SubscriptionEntitlements reader(boolean enforcement, Instant now) {
		return new SubscriptionEntitlements(repository, catalog(), Clock.fixed(now, ZoneOffset.UTC), () -> enforcement);
	}

	@Test
	void enforcedWorkspaceWithoutSubscriptionIsFree() {
		Entitlements entitlements = reader(true, T0).current(WORKSPACE);

		assertThat(entitlements.plan()).isEqualTo(Plan.FREE);
		assertThat(entitlements.copilot()).isNull();
	}

	@Test
	void withTheFlagOffWorkspaceWithoutSubscriptionGetsThePlusLimits() {
		Entitlements entitlements = reader(false, T0).current(WORKSPACE);

		assertThat(entitlements.plan()).isEqualTo(Plan.PLUS);
		assertThat(entitlements.status()).isNull();
		assertThat(entitlements.copilot()).isEqualTo(new CopilotAllowance(10, 100, 1_000_000, 3));
		assertThat(entitlements.insights().full()).isTrue();
	}

	@Test
	void withTheFlagOffAnExpiredTrialAlsoFallsBackToPlus() {
		stored = trial();

		Entitlements entitlements = reader(false, T0.plus(Duration.ofDays(11))).current(WORKSPACE);

		assertThat(entitlements.plan()).isEqualTo(Plan.PLUS);
		assertThat(entitlements.status()).isNull();
	}

	@Test
	void aRunningSubscriptionIsReadAsIsWithAnyFlag() {
		stored = trial();

		assertThat(reader(true, T0.plus(Duration.ofDays(1))).current(WORKSPACE).status())
				.isEqualTo(SubscriptionStatus.TRIALING);
		assertThat(reader(false, T0.plus(Duration.ofDays(1))).current(WORKSPACE).status())
				.isEqualTo(SubscriptionStatus.TRIALING);
	}

	@Test
	void aSubscriptionOfAnotherCatalogVersionIsAReadFailure() {
		stored = trial();
		SubscriptionEntitlements other = new SubscriptionEntitlements(repository,
				new PlanCatalog("plans-v2", true, "BRL", catalog().specs()), Clock.fixed(T0, ZoneOffset.UTC),
				() -> true);

		assertThatThrownBy(() -> other.current(WORKSPACE)).isInstanceOf(CatalogVersionMismatchException.class)
				.hasMessageContaining("plans-v1").hasMessageContaining("plans-v2");
		stored = null;
		assertThat(other.current(WORKSPACE).plan()).as("sem assinatura não há versão a comparar").isEqualTo(Plan.FREE);
	}

	@Test
	void anotherWorkspaceDoesNotSeeTheSubscription() {
		stored = trial();

		Entitlements other = reader(true, T0).current(new WorkspaceId(UUID.randomUUID()));

		assertThat(other.plan()).isEqualTo(Plan.FREE);
	}

}
