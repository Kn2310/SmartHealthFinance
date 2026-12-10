package com.smarthealthfinance.monetization.domain.repository;

import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.model.BillingWebhookEvent;

import java.time.Instant;
import java.util.List;

/** Porta dos webhooks gravados (ADR-0047 §6.3). Dados de sistema, sem Workspace: o evento só tem a ref do provedor. */
public interface BillingWebhookEvents {

    /**
     * Grava o evento, sem lançar se o {@code event_id} já existe (entrega repetida).
     *
     * @return false se já existia
     */
    boolean addIfAbsent(BillingWebhookEvent event);

    /**
     * Os pendentes com {@code next_attempt_at} vencido, travados com {@code FOR UPDATE SKIP LOCKED} até o fim da
     * transação: duas instâncias nunca pegam o mesmo evento.
     */
    List<BillingWebhookEvent> lockDue(BillingProviderCode provider, Instant now, int limit);

    /** Grava o estado depois de uma tentativa. */
    void save(BillingWebhookEvent event);

    /** Apaga PROCESSED e IGNORED processados antes de {@code cutoff} (retenção, ADR-0047 §6.7). */
    int deleteProcessedBefore(Instant cutoff);
}
