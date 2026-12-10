package com.smarthealthfinance.monetization.domain.enums;

/** Causa de uma transição, na auditoria e no evento {@code subscription.changed} (ADR-0046 §4, §6). */
public enum SubscriptionCause {
    TRIAL_STARTED,
    PERIOD_ENDED,
    GRACE_ENDED,
    SUPPORT,
    PROVIDER,
    // Causas do provedor de billing (ADR-0047 §9; adendos ao ADR-0046 §4 e §6).
    CHECKOUT_COMPLETED,
    TRIAL_CONVERTED,
    PLAN_CHANGED,
    DOWNGRADE_SCHEDULED,
    CANCEL_REQUESTED,
    RESUMED,
    PAYMENT_FAILED,
    PAYMENT_RECOVERED,
    RECONCILED
}
