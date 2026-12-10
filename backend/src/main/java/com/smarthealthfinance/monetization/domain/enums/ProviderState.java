package com.smarthealthfinance.monetization.domain.enums;

/**
 * Estado de uma assinatura no provedor, já neutro (sem nada da Stripe no nome dos valores além do vocabulário que o
 * ciclo de cobrança compartilha). A tradução para o estado do domínio é {@code ProviderStateMapping} (ADR-0047 §4).
 */
public enum ProviderState {
    TRIALING,
    ACTIVE,
    PAST_DUE,
    CANCELED,
    UNPAID,
    INCOMPLETE,
    INCOMPLETE_EXPIRED,
    PAUSED
}
