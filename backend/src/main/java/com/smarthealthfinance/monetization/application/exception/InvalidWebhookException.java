package com.smarthealthfinance.monetization.application.exception;

/** Webhook recusado (400): assinatura inválida ou {@code livemode} (ADR-0047 §3, §6). Nunca carrega o corpo. */
public final class InvalidWebhookException extends RuntimeException {

    /** Por que recusou; cada motivo tem a própria métrica. */
    public enum Reason {
        BAD_SIGNATURE,
        LIVEMODE,
        UNREADABLE,
        TOO_LARGE
    }

    private final Reason reason;

    public InvalidWebhookException(Reason reason) {
        super("Invalid webhook: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
