package com.smarthealthfinance.monetization.application.exception;

/** Trial já usado ou assinatura vigente (ADR-0046 §5): 409 {@code TRIAL_NOT_AVAILABLE}. */
public final class TrialNotAvailableException extends RuntimeException {

    public TrialNotAvailableException() {
        super("TrialNotAvailableException");
    }
}
