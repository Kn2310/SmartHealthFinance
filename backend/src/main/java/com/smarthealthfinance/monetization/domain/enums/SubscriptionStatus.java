package com.smarthealthfinance.monetization.domain.enums;

/** Estados da assinatura (ADR-0045 §5). {@code EXPIRED} é terminal: uma nova assinatura cria outra linha. */
public enum SubscriptionStatus {
    TRIALING,
    ACTIVE,
    PAST_DUE,
    CANCELED,
    EXPIRED
}
