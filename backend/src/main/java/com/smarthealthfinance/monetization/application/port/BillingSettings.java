package com.smarthealthfinance.monetization.application.port;

import java.time.Duration;

/** Configuração do billing (ADR-0047), implementada na infraestrutura a partir de {@code shf.billing.*}. */
public interface BillingSettings {

    /** Base das URLs de retorno do checkout e do portal ({@code APP_BASE_URL}); sempre montadas no backend. */
    String appBaseUrl();

    /** Caminho da tela de retorno, definido na Parte D (ex.: {@code /settings/plan}). */
    String returnPath();

    /**
     * Menor antecedência aceita pelo provedor para o fim do trial (ADR-0047 §5.2). Com menos que isso a cobrança é
     * imediata.
     */
    Duration minTrialEnd();

    /**
     * Quanto depois do prazo local uma assinatura do provedor espera, se o provedor estiver fora, antes de o job
     * expirá-la sem consultá-lo (ADR-0047, adendo de expiração).
     */
    Duration expiryGraceMargin();

    /** Tentativas de um evento de webhook antes de virar {@code FAILED} (ADR-0047 §6.4). */
    int webhookMaxAttempts();
}
