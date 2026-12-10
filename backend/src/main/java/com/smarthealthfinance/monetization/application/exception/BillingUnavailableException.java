package com.smarthealthfinance.monetization.application.exception;

/**
 * O provedor de cobrança não respondeu (timeout, rede, 5xx), recusou a chamada ou está mal configurado (preço fora do
 * catálogo): 503 {@code BILLING_UNAVAILABLE}, sem mudar nada local (ADR-0047 §2). A mensagem não carrega dado do
 * provedor nem da pessoa.
 */
public class BillingUnavailableException extends RuntimeException {

    public BillingUnavailableException(String reason) {
        super("Billing provider unavailable: " + reason);
    }

    public BillingUnavailableException(String reason, Throwable cause) {
        super("Billing provider unavailable: " + reason, cause);
    }
}
