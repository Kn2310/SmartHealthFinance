package com.smarthealthfinance.monetization.infrastructure.billing;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** O formato {@code Stripe-Signature} do adapter simulado: assinar, verificar, tolerância e rotação. */
class WebhookSignatureTest {

	private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
	private static final Duration TOLERANCE = Duration.ofMinutes(5);
	private static final byte[] BODY = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);
	private static final String SECRET = "segredo-de-teste-gerado-no-teste";

	@Test
	void aSignedBodyVerifiesWithinTheTolerance() {
		String header = WebhookSignature.sign(SECRET, NOW, BODY);

		assertThat(header).startsWith("t=" + NOW.getEpochSecond() + ",v1=");
		assertThat(WebhookSignature.verify(header, BODY, SECRET, NOW, TOLERANCE)).isTrue();
		assertThat(WebhookSignature.verify(header, BODY, SECRET, NOW.plus(Duration.ofMinutes(5)), TOLERANCE)).isTrue();
	}

	@Test
	void replayOutsideTheToleranceTamperingAndWrongSecretsAreRefused() {
		String header = WebhookSignature.sign(SECRET, NOW, BODY);

		assertThat(WebhookSignature.verify(header, BODY, SECRET, NOW.plus(Duration.ofMinutes(5)).plusSeconds(1), TOLERANCE))
				.isFalse();
		assertThat(WebhookSignature.verify(header, BODY, SECRET, NOW.minus(Duration.ofMinutes(6)), TOLERANCE)).isFalse();
		assertThat(WebhookSignature.verify(header, "{\"id\":\"evt_2\"}".getBytes(StandardCharsets.UTF_8), SECRET, NOW,
				TOLERANCE)).isFalse();
		assertThat(WebhookSignature.verify(header, BODY, "outro-segredo", NOW, TOLERANCE)).isFalse();
	}

	@Test
	void malformedOrMissingHeadersAreRefused() {
		for (String header : new String[] {null, "", "   ", "lixo", "t=abc,v1=00", "v1=00", "t=1"}) {
			assertThat(WebhookSignature.verify(header, BODY, SECRET, NOW, TOLERANCE)).isFalse();
		}
		assertThat(WebhookSignature.verify(WebhookSignature.sign(SECRET, NOW, BODY), BODY, "", NOW, TOLERANCE)).isFalse();
	}

	@Test
	void anyValidSignatureOfTheHeaderIsEnoughDuringARotation() {
		String valid = WebhookSignature.sign(SECRET, NOW, BODY);
		String rotated = "t=" + NOW.getEpochSecond() + ",v1=" + "0".repeat(64) + "," + valid.substring(valid.indexOf("v1="));

		assertThat(WebhookSignature.verify(rotated, BODY, SECRET, NOW, TOLERANCE)).isTrue();
	}

}
