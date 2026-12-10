package com.smarthealthfinance.monetization.domain.service;

import com.smarthealthfinance.monetization.domain.enums.ProviderState;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** A tabela do ADR-0047 §4.4, linha a linha. */
class ProviderStateMappingTest {

	@ParameterizedTest(name = "{0} (cancelAtPeriodEnd={1}) -> {2}")
	@CsvSource({
			"TRIALING,           false, TRIALING",
			"TRIALING,           true,  CANCELED",
			"ACTIVE,             false, ACTIVE",
			"ACTIVE,             true,  CANCELED",
			"PAST_DUE,           false, PAST_DUE",
			"PAST_DUE,           true,  PAST_DUE",
			"CANCELED,           false, EXPIRED",
			"CANCELED,           true,  EXPIRED",
			"UNPAID,             false, EXPIRED",
			"INCOMPLETE_EXPIRED, false, EXPIRED"})
	void mapsToTheDomainStatus(ProviderState state, boolean cancelAtPeriodEnd, SubscriptionStatus expected) {
		assertThat(ProviderStateMapping.toStatus(state, cancelAtPeriodEnd)).contains(expected);
	}

	@Test
	void incompleteMeansNoSubscriptionYetAndPausedIsNotUsed() {
		assertThat(ProviderStateMapping.toStatus(ProviderState.INCOMPLETE, false)).isEqualTo(Optional.empty());
		assertThat(ProviderStateMapping.toStatus(ProviderState.INCOMPLETE, true)).isEqualTo(Optional.empty());
		assertThat(ProviderStateMapping.toStatus(ProviderState.PAUSED, false)).isEqualTo(Optional.empty());
	}

	@Test
	void everyProviderStateIsCovered() {
		for (ProviderState state : ProviderState.values()) {
			// Sem exceção para nenhum valor do enum: um estado novo precisa de uma linha na tabela.
			ProviderStateMapping.toStatus(state, false);
			ProviderStateMapping.toStatus(state, true);
		}
	}

}
