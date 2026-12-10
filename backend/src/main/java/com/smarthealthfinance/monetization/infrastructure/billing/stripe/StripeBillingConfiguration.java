package com.smarthealthfinance.monetization.infrastructure.billing.stripe;

import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.infrastructure.billing.BillingMetrics;
import com.smarthealthfinance.monetization.infrastructure.config.BillingProperties;
import com.stripe.StripeClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;

/**
 * Liga o adapter da Stripe só com {@code shf.billing.provider=stripe} (ADR-0047 §1, §3). Sem chave de teste, a API não
 * sobe: uma chave {@code live} (ou qualquer outra que não seja {@code sk_test_} ou {@code rk_test_}) é recusada na
 * subida, sem repetir o valor na mensagem. Depois da subida, confere os Prices com o catálogo.
 */
@Configuration
@ConditionalOnProperty(prefix = "shf.billing", name = "provider", havingValue = "stripe")
class StripeBillingConfiguration {

    private static final int MAX_NETWORK_RETRIES = 1;

    @Bean
    StripeBillingProvider stripeBillingProvider(BillingProperties properties, PlanCatalog catalog,
                                                BillingMetrics metrics, JsonMapper json, Clock clock) {
        BillingProperties.Stripe config = properties.stripe();
        requireSandboxKey(config.secretKey());
        if (!config.webhookSecret().startsWith("whsec_")) {
            throw new IllegalStateException("shf.billing.stripe.webhook-secret must be the endpoint signing secret");
        }
        int timeoutMs = (int) config.timeout().toMillis();
        StripeClient.StripeClientBuilder builder = StripeClient.builder()
                .setApiKey(config.secretKey())
                .setConnectTimeout(timeoutMs)
                .setReadTimeout(timeoutMs)
                .setMaxNetworkRetries(MAX_NETWORK_RETRIES);
        if (!config.apiBase().isBlank()) {
            builder.setApiBase(config.apiBase());
        }
        return new StripeBillingProvider(builder.build(), new StripePrices(config.pricePlus(), config.pricePro()),
                catalog, metrics, json, clock, config.webhookSecret(), properties.webhook().tolerance());
    }

    @EventListener(ApplicationReadyEvent.class)
    void validatePricesOnStartup(ApplicationReadyEvent event) {
        event.getApplicationContext().getBean(StripeBillingProvider.class).validatePrices();
    }

    /** Só chave de teste: {@code sk_test_} ou a restrita {@code rk_test_}. Nunca ecoa o valor. */
    static void requireSandboxKey(String key) {
        if (key == null || !(key.startsWith("sk_test_") || key.startsWith("rk_test_"))) {
            throw new IllegalStateException(
                    "shf.billing.stripe.secret-key must be a Stripe test key (sk_test_ or rk_test_); "
                            + "only the sandbox is supported");
        }
    }
}
