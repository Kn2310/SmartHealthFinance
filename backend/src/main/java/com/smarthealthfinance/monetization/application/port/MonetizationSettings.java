package com.smarthealthfinance.monetization.application.port;

/** Configuração do módulo (ADR-0046 §12), implementada na infraestrutura a partir de {@code shf.monetization.*}. */
public interface MonetizationSettings {

    /**
     * Ligada, vale o ADR-0045 (Free implícito). Desligada (transição até a UI da Parte D), o Workspace sem assinatura
     * vigente recebe os entitlements do Plus.
     */
    boolean enforcement();
}
