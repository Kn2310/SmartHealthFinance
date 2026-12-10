package com.smarthealthfinance.monetization.application.exception;

/** O provedor não conhece a sessão ou a assinatura pedida. Sem o id na mensagem. */
public final class ProviderObjectNotFoundException extends RuntimeException {

    public ProviderObjectNotFoundException() {
        super("ProviderObjectNotFoundException");
    }
}
