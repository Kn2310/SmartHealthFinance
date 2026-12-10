package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingSettings;
import com.smarthealthfinance.monetization.application.service.SubscriptionSync;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;

import static com.smarthealthfinance.monetization.MonetizationFixtures.T0;
import static com.smarthealthfinance.monetization.MonetizationFixtures.trial;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Uma linha com erro não derruba o lote de expiração (ADR-0046 §7). */
@ExtendWith(OutputCaptureExtension.class)
class ExpireSubscriptionsTest {

	@Test
	void aRowThatFailsIsCountedAndLoggedWithoutItsMessageAndTheNextOneStillExpires(CapturedOutput output) {
		Subscription broken = trial();
		Subscription healthy = trial();
		SubscriptionRepository repository = mock(SubscriptionRepository.class);
		SubscriptionSync sync = mock(SubscriptionSync.class);
		BillingProvider provider = mock(BillingProvider.class);
		BillingSettings settings = mock(BillingSettings.class);
		when(settings.expiryGraceMargin()).thenReturn(Duration.ofHours(24));
		when(repository.findDue(any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of(broken, healthy));
		when(sync.expireIfDue(eq(broken.workspaceId()), eq(broken.id())))
				.thenThrow(new IllegalStateException("mensagem-sensivel-do-erro"));
		when(sync.expireIfDue(eq(healthy.workspaceId()), eq(healthy.id()))).thenReturn(true);
		SimpleMeterRegistry meters = new SimpleMeterRegistry();
		ExpireSubscriptions expire = new ExpireSubscriptions(repository, sync, provider, settings,
				Clock.fixed(T0, ZoneOffset.UTC), meters);

		int expired = expire.execute();

		assertThat(expired).isEqualTo(1);
		verify(sync).expireIfDue(healthy.workspaceId(), healthy.id());
		assertThat(meters.counter("shf.subscriptions.expiry.failures").count()).isEqualTo(1.0);
		assertThat(meters.counter("shf.subscriptions.expired").count()).isEqualTo(1.0);
		assertThat(output.getAll()).contains("IllegalStateException").contains(broken.id().toString())
				.doesNotContain("mensagem-sensivel-do-erro");
	}

}
