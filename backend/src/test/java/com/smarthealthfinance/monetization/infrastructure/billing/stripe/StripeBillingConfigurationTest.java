package com.smarthealthfinance.monetization.infrastructure.billing.stripe;

import com.smarthealthfinance.monetization.infrastructure.billing.BillingMetrics;
import com.smarthealthfinance.monetization.infrastructure.config.BillingProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import static com.smarthealthfinance.monetization.MonetizationFixtures.catalog;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Só sandbox (ADR-0047 §3): a API recusa subir com qualquer chave que não seja de teste, sem repetir o valor. As chaves
 * deste teste são montadas na hora, a partir de pedaços: nenhum valor parecido com uma chave fica no código.
 */
class StripeBillingConfigurationTest {

	private static String key(String kind, String mode) {
		return kind + "_" + mode + "_" + UUID.randomUUID().toString().replace("-", "");
	}

	private static BillingProperties properties(String secretKey, String webhookSecret) {
		return new BillingProperties("stripe", "http://localhost:3000", "/profile/plan", Duration.ofHours(48), Duration.ofHours(24),
				new BillingProperties.Webhook(Duration.ofMinutes(5), 10, 5000),
				new BillingProperties.Reconciliation("0 35 * * * *"), new BillingProperties.Jobs(false, "0 40 3 * * *"),
				new BillingProperties.Simulated("", false),
				new BillingProperties.Stripe(secretKey, webhookSecret, "price_a", "price_b", "", Duration.ofSeconds(5)));
	}

	private static void create(String secretKey, String webhookSecret) {
		new StripeBillingConfiguration().stripeBillingProvider(properties(secretKey, webhookSecret), catalog(),
				new BillingMetrics(new SimpleMeterRegistry()), JsonMapper.builder().build(), Clock.systemUTC());
	}

	@Test
	void testKeysAreAccepted() {
		assertThatCode(() -> StripeBillingConfiguration.requireSandboxKey(key("sk", "test"))).doesNotThrowAnyException();
		assertThatCode(() -> StripeBillingConfiguration.requireSandboxKey(key("rk", "test"))).doesNotThrowAnyException();
		assertThatCode(() -> create(key("sk", "test"), "whsec_" + UUID.randomUUID())).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@ValueSource(strings = {"sk_live_", "rk_live_", "pk_test_", "whsec_", "sk_", "qualquer coisa"})
	@NullAndEmptySource
	void anythingThatIsNotATestKeyStopsTheStartupWithoutEchoingIt(String prefix) {
		String secret = prefix == null ? null : prefix + UUID.randomUUID().toString().replace("-", "");

		assertThatThrownBy(() -> create(secret, "whsec_" + UUID.randomUUID()))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("test key")
				.satisfies(error -> {
					if (secret != null && !secret.isEmpty()) {
						assertThat(error.getMessage()).doesNotContain(secret);
					}
				});
	}

	@Test
	void aWebhookSecretThatIsNotAnEndpointSigningSecretStopsTheStartup() {
		assertThatThrownBy(() -> create(key("sk", "test"), "")).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> create(key("sk", "test"), "sk_test_confundido"))
				.isInstanceOf(IllegalStateException.class).hasMessageNotContaining("sk_test_confundido");
	}

	@Test
	void theConfigurationNeverPrintsItsSecrets() {
		String secretKey = key("sk", "test");
		String webhook = "whsec_" + UUID.randomUUID();

		assertThat(properties(secretKey, webhook).toString()).doesNotContain(secretKey).doesNotContain(webhook);
	}

}
