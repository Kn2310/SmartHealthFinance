package com.smarthealthfinance.monetization.domain.exception;

import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;

/** Transição fora do ciclo de vida do ADR-0045 §5. A mensagem traz só códigos, nunca dados da pessoa. */
public final class InvalidSubscriptionTransitionException extends RuntimeException {

    private final SubscriptionStatus from;
    private final String action;

    public InvalidSubscriptionTransitionException(SubscriptionStatus from, String action) {
        super("Invalid subscription transition " + action + " from " + from);
        this.from = from;
        this.action = action;
    }

    public SubscriptionStatus from() {
        return from;
    }

    public String action() {
        return action;
    }
}
