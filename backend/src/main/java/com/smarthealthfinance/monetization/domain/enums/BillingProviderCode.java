package com.smarthealthfinance.monetization.domain.enums;

/**
 * Provedor de billing que originou uma assinatura (ADR-0047 §8). {@code SIMULATED} é o adapter de CI, testes e local sem
 * chaves; só {@code STRIPE} cobra de verdade (e só em sandbox na Parte C).
 */
public enum BillingProviderCode {
    STRIPE,
    SIMULATED
}
