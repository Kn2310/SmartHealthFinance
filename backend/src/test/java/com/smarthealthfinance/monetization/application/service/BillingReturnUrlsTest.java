package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.monetization.application.port.BillingProvider.ReturnUrls;
import com.smarthealthfinance.monetization.application.port.BillingSettings;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** As URLs de volta são montadas só da configuração (ADR-0047 §5.3). */
class BillingReturnUrlsTest {

	private static BillingReturnUrls urls(String base, String path) {
		return new BillingReturnUrls(new BillingSettings() {
			@Override
			public String appBaseUrl() {
				return base;
			}

			@Override
			public String returnPath() {
				return path;
			}

			@Override
			public Duration minTrialEnd() {
				return Duration.ofHours(48);
			}

			@Override
			public Duration expiryGraceMargin() {
				return Duration.ofHours(24);
			}

			@Override
			public int webhookMaxAttempts() {
				return 10;
			}
		});
	}

	@Test
	void checkoutReturnsToTheConfiguredPageWithTheSessionPlaceholder() {
		ReturnUrls checkout = urls("https://app.staging.example", "/profile/plan").checkout();

		assertThat(checkout.success()).isEqualTo("https://app.staging.example/profile/plan?checkout={CHECKOUT_SESSION_ID}");
		assertThat(checkout.cancel()).isEqualTo("https://app.staging.example/profile/plan?checkout=canceled");
	}

	@Test
	void slashesAreNormalizedAndThePortalReturnsToThePage() {
		assertThat(urls("http://localhost:3000/", "profile/plan").portal())
				.isEqualTo("http://localhost:3000/profile/plan");
		assertThat(urls("http://localhost:3000//", "/profile/plan").checkout().success())
				.startsWith("http://localhost:3000/profile/plan?");
	}

}
