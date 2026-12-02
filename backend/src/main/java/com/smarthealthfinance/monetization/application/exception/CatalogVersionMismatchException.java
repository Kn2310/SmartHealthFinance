package com.smarthealthfinance.monetization.application.exception;

/**
 * A assinatura vigente foi gravada com uma versão de catálogo diferente da carregada (ADR-0046 §3, adendo de
 * 2026-12-02). É falha de leitura dos entitlements: o Copilot fecha com 503 e os Insights seguem a regra do Free. A
 * mensagem não carrega dado do Workspace.
 */
public class CatalogVersionMismatchException extends IllegalStateException {

    public CatalogVersionMismatchException(String stored, String loaded) {
        super("Subscription catalog version " + stored + " differs from the loaded catalog " + loaded);
    }
}
