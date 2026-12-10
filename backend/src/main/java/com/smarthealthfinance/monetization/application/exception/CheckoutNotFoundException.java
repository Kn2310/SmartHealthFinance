package com.smarthealthfinance.monetization.application.exception;

/** Sessão inexistente ou de outro Workspace, indistinguíveis de propósito (ADR-0047 §5.3): 404 {@code CHECKOUT_NOT_FOUND}. */
public final class CheckoutNotFoundException extends RuntimeException {

    public CheckoutNotFoundException() {
        super("CheckoutNotFoundException");
    }
}
