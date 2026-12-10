package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.model.BillingWebhookEvent;
import com.smarthealthfinance.monetization.domain.repository.BillingWebhookEvents;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A fila dos webhooks gravados (ADR-0047 §6.4). Pegar o lote é uma transação curta: trava os devidos com
 * {@code FOR UPDATE SKIP LOCKED} e adianta o {@code next_attempt_at} de cada um (reserva), para que nenhuma outra
 * instância os pegue enquanto este processa, e solta os locks no commit. Assim a chamada HTTP ao provedor nunca segura
 * transação nem lock. Se o processamento morrer, a reserva vence e o evento volta à fila.
 */
@Service
public class BillingWebhookQueue {

    private static final Logger log = LoggerFactory.getLogger(BillingWebhookQueue.class);

    private final BillingWebhookEvents events;
    private final MeterRegistry meters;

    public BillingWebhookQueue(BillingWebhookEvents events, MeterRegistry meters) {
        this.events = events;
        this.meters = meters;
    }

    /**
     * Pega o lote devido, conta a tentativa de cada evento e o reserva por {@code lease}. Um evento que já gastou as
     * {@code maxAttempts} tentativas sem nunca concluir (o processamento morreu em todas) vira {@code FAILED} aqui, sem
     * ser entregue de novo.
     */
    @Transactional
    public List<BillingWebhookEvent> claim(BillingProviderCode provider, Instant now, int limit, Duration lease,
                                           int maxAttempts) {
        List<BillingWebhookEvent> claimed = new ArrayList<>();
        for (BillingWebhookEvent event : events.lockDue(provider, now, limit)) {
            if (event.attempts() >= maxAttempts) {
                event.markFailed("LEASE_EXPIRED", now);
                meters.counter("shf.billing.webhook.events", "state", "failed").increment();
                log.warn("Billing webhook failed type={} code=LEASE_EXPIRED attempts={}", event.eventType(),
                        event.attempts());
            } else {
                event.lease(now.plus(lease));
                claimed.add(event);
            }
            events.save(event);
        }
        return claimed;
    }
}
