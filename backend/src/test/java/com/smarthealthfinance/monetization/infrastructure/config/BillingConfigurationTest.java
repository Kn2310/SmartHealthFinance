package com.smarthealthfinance.monetization.infrastructure.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A sessão simulada que já nasce paga só vale em desenvolvimento e teste (ADR-0047 §2). */
class BillingConfigurationTest {

	private static MockEnvironment profiles(String... active) {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles(active);
		return environment;
	}

	@ParameterizedTest
	@ValueSource(strings = {"local", "dev", "test"})
	void autoPayIsAllowedInTheDevelopmentAndTestProfiles(String profile) {
		assertThatCode(() -> BillingConfiguration.requireSafeAutoPay(true, profiles(profile))).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@ValueSource(strings = {"staging", "prod", "seed"})
	void autoPayStopsTheStartupOutsideThoseProfiles(String profile) {
		assertThatThrownBy(() -> BillingConfiguration.requireSafeAutoPay(true, profiles(profile)))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("auto-pay");
	}

	@Test
	void noProfileAtAllIsNotADevelopmentProfileEither() {
		assertThatThrownBy(() -> BillingConfiguration.requireSafeAutoPay(true, profiles()))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void autoPayOffNeverBlocksAnything() {
		assertThatCode(() -> BillingConfiguration.requireSafeAutoPay(false, profiles("staging", "prod")))
				.doesNotThrowAnyException();
		assertThatCode(() -> BillingConfiguration.requireSafeAutoPay(false, profiles())).doesNotThrowAnyException();
	}

}
