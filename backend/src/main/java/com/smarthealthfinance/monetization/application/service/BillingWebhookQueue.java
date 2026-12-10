package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.model.BillingWebhookEvent;
import com.smarthealthfinance.monetization.domain.repository.BillingWebhookEvents;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * A fila dos webhooks gravados (ADR-0047 §6.4). Pegar o lote é uma transação curta: trava os devidos com
 * {@code FOR UPDATE SKIP LOCKED} e adianta o {@code next_attempt_at} de cada um (reserva), para que nenhuma outra
 * instância os pegue enquanto este processa, e solta os locks no commit. Assim a chamada HTTP ao provedor nunca segura
 * transação nem lock. Se o processamento morrer, a reserva vence e o evento volta à fila.
 */
@Service
public class BillingWebhookQueue {

    private final BillingWebhookEvents events;

    public BillingWebhookQueue(BillingWebhookEvents events) {
        this.events = events;
    }

    @Transactional
    public List<BillingWebhookEvent> claim(BillingProviderCode provider, Instant now, int limit, Duration lease) {
        List<BillingWebhookEvent> due = events.lockDue(provider, now, limit);
        for (BillingWebhookEvent event : due) {
            event.lease(now.plus(lease));
            events.save(event);
        }
        return due;
    }
}
