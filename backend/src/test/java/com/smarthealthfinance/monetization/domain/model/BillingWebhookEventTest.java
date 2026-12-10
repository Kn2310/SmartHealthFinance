package com.smarthealthfinance.monetization.domain.model;

import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.WebhookEventStatus;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Estados, tentativas e backoff do webhook gravado (ADR-0047 §6.4). */
class BillingWebhookEventTest {

	private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");

	private static BillingWebhookEvent pending() {
		return BillingWebhookEvent.received(UUID.randomUUID(), BillingProviderCode.SIMULATED, "evt_1",
				"customer.subscription.updated", "sub_1", false, NOW);
	}

	@Test
	void backoffDoublesFromTenSecondsAndStopsAtFifteenMinutes() {
		assertThat(BillingWebhookEvent.backoff(1)).isEqualTo(Duration.ofSeconds(10));
		assertThat(BillingWebhookEvent.backoff(2)).isEqualTo(Duration.ofSeconds(20));
		assertThat(BillingWebhookEvent.backoff(3)).isEqualTo(Duration.ofSeconds(40));
		assertThat(BillingWebhookEvent.backoff(8)).isEqualTo(Duration.ofMinutes(15));
		assertThat(BillingWebhookEvent.backoff(60)).isEqualTo(Duration.ofMinutes(15));
		assertThatThrownBy(() -> BillingWebhookEvent.backoff(0)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void aTransientFailureGoesBackToTheQueueUntilTheAttemptsRunOut() {
		BillingWebhookEvent event = pending();

		for (int attempt = 1; attempt < 10; attempt++) {
			event.lease(NOW.plusSeconds(120));
			assertThat(event.retryLater("PROVIDER_UNAVAILABLE", NOW, 10)).isFalse();
			assertThat(event.status()).isEqualTo(WebhookEventStatus.PENDING);
			assertThat(event.attempts()).isEqualTo(attempt);
			assertThat(event.nextAttemptAt()).isEqualTo(NOW.plus(BillingWebhookEvent.backoff(attempt)));
		}
		event.lease(NOW.plusSeconds(120));
		assertThat(event.retryLater("PROVIDER_UNAVAILABLE", NOW, 10)).as("décima tentativa").isTrue();
		assertThat(event.status()).isEqualTo(WebhookEventStatus.FAILED);
		assertThat(event.attempts()).isEqualTo(10);
		assertThat(event.lastErrorCode()).isEqualTo("PROVIDER_UNAVAILABLE");
	}

	@Test
	void theLeaseCountsTheAttemptAndHidesTheEventUntilItExpires() {
		BillingWebhookEvent event = pending();

		event.lease(NOW.plusSeconds(120));
		event.lease(NOW.plusSeconds(300));

		assertThat(event.attempts()).as("cada reserva é uma tentativa, mesmo que o processamento morra").isEqualTo(2);
		assertThat(event.nextAttemptAt()).isEqualTo(NOW.plusSeconds(300));
		assertThat(event.status()).isEqualTo(WebhookEventStatus.PENDING);
	}

	@Test
	void processedIgnoredAndFailedAreFinal() {
		BillingWebhookEvent processed = pending();
		processed.lease(NOW.plusSeconds(120));
		processed.markProcessed(NOW);
		assertThat(processed.attempts()).as("a tentativa é contada na reserva, uma vez só").isEqualTo(1);
		assertThat(processed.status()).isEqualTo(WebhookEventStatus.PROCESSED);
		assertThat(processed.processedAt()).isEqualTo(NOW);
		assertThatThrownBy(() -> processed.markProcessed(NOW)).isInstanceOf(IllegalStateException.class);

		BillingWebhookEvent ignored = pending();
		ignored.markIgnored("UNHANDLED_TYPE", NOW);
		assertThat(ignored.status()).isEqualTo(WebhookEventStatus.IGNORED);
		assertThat(ignored.lastErrorCode()).isEqualTo("UNHANDLED_TYPE");

		BillingWebhookEvent failed = pending();
		failed.markFailed("WORKSPACE_MISMATCH", NOW);
		assertThat(failed.status()).isEqualTo(WebhookEventStatus.FAILED);
		assertThatThrownBy(() -> failed.retryLater("X", NOW, 10)).isInstanceOf(IllegalStateException.class);
	}

}
