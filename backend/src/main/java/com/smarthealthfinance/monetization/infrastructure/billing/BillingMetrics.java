package com.smarthealthfinance.monetization.infrastructure.billing;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Métricas dos adapters de billing. Só contadores sem id do provedor nem dado da pessoa (ADR-0047 §Operational). */
@Component
public class BillingMetrics {

    private final MeterRegistry meters;

    public BillingMetrics(MeterRegistry meters) {
        this.meters = meters;
    }

    /** Uma chamada ao provedor falhou (timeout, rede, 5xx ou recusa); {@code operation} é o nome da operação da porta. */
    public void providerFailure(String operation) {
        meters.counter("shf.billing.provider.failures", "operation", operation).increment();
    }

    /** Os Prices do provedor não conferem com o catálogo: checkout e troca de plano ficam fechados. */
    public void priceMismatch() {
        meters.counter("shf.billing.prices.mismatch").increment();
    }
}
