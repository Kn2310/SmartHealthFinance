package com.smarthealthfinance.monetization.application.exception;

/** Já há uma assinatura vigente que impede um novo checkout (ADR-0047 §5.1): 409 {@code SUBSCRIPTION_ACTIVE}. */
public final class SubscriptionActiveException extends RuntimeException {

    public SubscriptionActiveException() {
        super("SubscriptionActiveException");
    }
}
