package com.smarthealthfinance.monetization.application.exception;

/**
 * A ação exige uma assinatura paga ativa e o Workspace não tem uma em estado compatível (ADR-0047 §5.4, §5.5): 409
 * {@code SUBSCRIPTION_NOT_ACTIVE}.
 */
public final class SubscriptionNotActiveException extends RuntimeException {

    public SubscriptionNotActiveException() {
        super("SubscriptionNotActiveException");
    }
}
