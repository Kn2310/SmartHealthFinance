package com.smarthealthfinance.monetization.infrastructure.config;

import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.infrastructure.billing.BillingMetrics;
import com.smarthealthfinance.monetization.infrastructure.billing.simulated.SimulatedBillingProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.Locale;
import java.util.Set;

/**
 * Escolhe o provedor de billing (ADR-0047 §2): o simulado por padrão, o da Stripe só com
 * {@code shf.billing.provider=stripe} (ver {@code StripeBillingConfiguration}). Valor desconhecido impede a API de subir.
 */
@Configuration
class BillingConfiguration {

    private static final Logger log = LoggerFactory.getLogger(BillingConfiguration.class);
    private static final Set<String> PROVIDERS = Set.of("simulated", "stripe");

    /**
     * A sessão simulada que já nasce paga é só para desenvolvimento e teste: fora dos perfis {@code local}, {@code dev}
     * e {@code test} a API não sobe com ela ligada (assinaturas pagas sem pagar). Sem valores na mensagem.
     */
    static void requireSafeAutoPay(boolean autoPay, Environment environment) {
        if (autoPay && !environment.acceptsProfiles(Profiles.of("local", "dev", "test"))) {
            throw new IllegalStateException(
                    "shf.billing.simulated.auto-pay is only allowed with the local, dev or test profile");
        }
    }

    @Bean
    InitializingBean billingProviderSelection(BillingProperties properties) {
        return () -> {
            String provider = properties.provider().strip().toLowerCase(Locale.ROOT);
            if (!PROVIDERS.contains(provider) || !provider.equals(properties.provider())) {
                throw new IllegalStateException("shf.billing.provider must be simulated or stripe");
            }
            log.info("Billing provider provider={} jobs={}", provider, properties.jobs().enabled());
        };
    }

    @Bean
    @ConditionalOnProperty(prefix = "shf.billing", name = "provider", havingValue = "simulated", matchIfMissing = true)
    SimulatedBillingProvider simulatedBillingProvider(PlanCatalog catalog, Clock clock, JsonMapper json,
                                                      BillingMetrics metrics, BillingProperties properties,
                                                      Environment environment) {
        requireSafeAutoPay(properties.simulated().autoPay(), environment);
        return new SimulatedBillingProvider(catalog, clock, json, metrics, properties.simulated().webhookSecret(),
                properties.simulated().autoPay());
    }
}
