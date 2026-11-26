package com.smarthealthfinance.monetization.domain.enums;

/** Causa de uma transição, na auditoria e no evento {@code subscription.changed} (ADR-0046 §4, §6). */
public enum SubscriptionCause {
    TRIAL_STARTED,
    PERIOD_ENDED,
    GRACE_ENDED,
    SUPPORT,
    PROVIDER
}
