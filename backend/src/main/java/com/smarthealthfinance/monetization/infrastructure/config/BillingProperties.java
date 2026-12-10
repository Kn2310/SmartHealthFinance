package com.smarthealthfinance.monetization.infrastructure.config;

import com.smarthealthfinance.monetization.application.port.BillingSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Configuração do billing (ADR-0047), {@code shf.billing.*}. O provedor padrão é o simulado: o da Stripe só com
 * {@code provider=stripe} e as chaves vindas do ambiente (nunca versionadas). Chaves e segredos não aparecem no
 * {@code toString}.
 *
 * @param provider    {@code simulated} (padrão) ou {@code stripe}
 * @param appBaseUrl  base das URLs de retorno; sempre montadas no backend
 * @param returnPath  caminho da tela de retorno (a Parte D define a tela; este é o padrão provisório)
 * @param minTrialEnd menor antecedência que a Stripe aceita para {@code trial_end}; com menos, a cobrança é imediata
 * @param expiryGraceMargin quanto depois do prazo local o job espera, com o provedor fora, antes de expirar uma
 *                    assinatura do provedor sem consultá-lo
 */
@ConfigurationProperties("shf.billing")
public record BillingProperties(
        @DefaultValue("simulated") String provider,
        @DefaultValue("http://localhost:3000") String appBaseUrl,
        @DefaultValue("/profile/plan") String returnPath,
        @DefaultValue("48h") Duration minTrialEnd,
        @DefaultValue("24h") Duration expiryGraceMargin,
        @DefaultValue Webhook webhook,
        @DefaultValue Reconciliation reconciliation,
        @DefaultValue Jobs jobs,
        @DefaultValue Simulated simulated,
        @DefaultValue Stripe stripe) implements BillingSettings {

    @Override
    public int webhookMaxAttempts() {
        return webhook.maxAttempts();
    }

    /**
     * @param tolerance   diferença máxima entre o relógio do evento e o nosso (replay), padrão da Stripe: 5 minutos
     * @param maxAttempts tentativas antes de {@code FAILED}
     * @param intervalMs pausa entre as execuções do job, em milissegundos
     */
    public record Webhook(@DefaultValue("5m") Duration tolerance, @DefaultValue("10") int maxAttempts,
                          @DefaultValue("5000") long intervalMs) {
    }

    /** @param cron horário, no fuso de negócio */
    public record Reconciliation(@DefaultValue("0 35 * * * *") String cron) {
    }

    /** @param enabled liga os jobs (webhook, reconciliação, retenção); os testes desligam e chamam os casos de uso */
    public record Jobs(@DefaultValue("true") boolean enabled,
                       @DefaultValue("0 40 3 * * *") String purgeCron) {
    }

    /**
     * @param webhookSecret segredo da assinatura dos eventos simulados; vazio gera um aleatório a cada subida
     * @param autoPay       a sessão simulada já nasce paga (fluxo local sem Stripe); os testes mandam pagar
     */
    public record Simulated(@DefaultValue("") String webhookSecret, @DefaultValue("false") boolean autoPay) {

        @Override
        public String toString() {
            return "Simulated[autoPay=" + autoPay + "]";
        }
    }

    /**
     * @param apiBase     vazio usa a API da Stripe; os testes apontam para um servidor local
     * @param pricePlus   Price mensal em BRL do Plus ({@code price_...})
     * @param pricePro    Price mensal em BRL do Pro
     * @param timeout     leitura e conexão com a API
     */
    public record Stripe(@DefaultValue("") String secretKey, @DefaultValue("") String webhookSecret,
                         @DefaultValue("") String pricePlus, @DefaultValue("") String pricePro,
                         @DefaultValue("") String apiBase, @DefaultValue("10s") Duration timeout) {

        @Override
        public String toString() {
            return "Stripe[configured=" + !secretKey.isBlank() + "]";
        }
    }
}
