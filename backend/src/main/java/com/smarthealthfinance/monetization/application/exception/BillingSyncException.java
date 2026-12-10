package com.smarthealthfinance.monetization.application.exception;

/**
 * O que o provedor diz não pode ser aplicado e repetir não resolve (Workspace do snapshot diferente do da assinatura,
 * segunda assinatura paga no mesmo Workspace). O evento vira {@code FAILED} na hora, com o código (ADR-0047 §6.4).
 */
public final class BillingSyncException extends RuntimeException {

    private final String code;

    public BillingSyncException(String code) {
        super("Billing sync rejected: " + code);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
