package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.exception.BillingSyncException;
import com.smarthealthfinance.monetization.application.exception.BillingUnavailableException;
import com.smarthealthfinance.monetization.application.exception.SubscriptionActiveException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingSettings;
import com.smarthealthfinance.monetization.application.service.BillingWebhookHandler;
import com.smarthealthfinance.monetization.application.service.BillingWebhookQueue;
import com.smarthealthfinance.monetization.domain.model.BillingWebhookEvent;
import com.smarthealthfinance.monetization.domain.repository.BillingWebhookEvents;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Job dos webhooks gravados (ADR-0047 §6.4): a cada 5 s reserva os pendentes vencidos ({@link BillingWebhookQueue}, uma
 * transação curta com {@code FOR UPDATE SKIP LOCKED}), consulta o provedor fora de qualquer transação, aplica cada um na
 * própria transação e grava o resultado. Falha transitória volta à fila com backoff, até o limite de
 * tentativas; depois vira {@code FAILED} (alerta da Parte E). Conflito que repetir não resolve vai direto a
 * {@code FAILED}. Os logs só levam o código, nunca o corpo nem o id do provedor (só em debug).
 */
@Service
public class ProcessBillingWebhooks {

    /** Eventos por execução; o que sobrar fica para a execução seguinte. */
    public static final int BATCH_LIMIT = 10;

    /** Reserva de cada evento pego: se o processamento morrer, ele volta à fila depois disso. */
    static final Duration LEASE = Duration.ofMinutes(2);

    private static final Logger log = LoggerFactory.getLogger(ProcessBillingWebhooks.class);

    private final BillingWebhookEvents events;
    private final BillingWebhookQueue queue;
    private final BillingWebhookHandler handler;
    private final BillingProvider provider;
    private final BillingSettings settings;
    private final Clock clock;
    private final MeterRegistry meters;

    public ProcessBillingWebhooks(BillingWebhookEvents events, BillingWebhookQueue queue, BillingWebhookHandler handler,
                                  BillingProvider provider, BillingSettings settings, Clock clock,
                                  MeterRegistry meters) {
        this.events = events;
        this.queue = queue;
        this.handler = handler;
        this.provider = provider;
        this.settings = settings;
        this.clock = clock;
        this.meters = meters;
    }

    /** @return quantos eventos foram tratados (qualquer resultado) */
    public int execute() {
        Instant now = clock.instant();
        List<BillingWebhookEvent> due = queue.claim(provider.code(), now, BATCH_LIMIT, LEASE,
                settings.webhookMaxAttempts());
        for (BillingWebhookEvent event : due) {
            handle(event, now);
            events.save(event);
        }
        return due.size();
    }

    private void handle(BillingWebhookEvent event, Instant now) {
        try {
            BillingWebhookHandler.Outcome outcome = handler.handle(event);
            if (outcome.applied()) {
                event.markProcessed(now);
                count("processed");
            } else {
                event.markIgnored(outcome.ignoredCode(), now);
                count("ignored");
            }
        } catch (BillingSyncException e) {
            event.markFailed(e.code(), now);
            count("failed");
            log.warn("Billing webhook failed type={} code={}", event.eventType(), e.code());
        } catch (SubscriptionActiveException e) {
            // Uma segunda assinatura paga no mesmo Workspace (cobrança em dobro no provedor): alerta, não retentativa.
            event.markFailed("SUBSCRIPTION_CONFLICT", now);
            count("failed");
            log.warn("Billing webhook failed type={} code=SUBSCRIPTION_CONFLICT", event.eventType());
        } catch (BillingUnavailableException e) {
            retry(event, "PROVIDER_UNAVAILABLE", now);
        } catch (RuntimeException e) {
            // Qualquer outra falha pode ser passageira (banco, lock): tenta de novo, sem a mensagem no log.
            retry(event, "INTERNAL_ERROR", now);
            log.warn("Billing webhook error type={} error={}", event.eventType(), e.getClass().getSimpleName());
        }
    }

    private void retry(BillingWebhookEvent event, String code, Instant now) {
        boolean exhausted = event.retryLater(code, now, settings.webhookMaxAttempts());
        if (exhausted) {
            count("failed");
            log.warn("Billing webhook failed type={} code={} attempts={}", event.eventType(), code,
                    event.attempts());
        } else {
            count("retry");
        }
    }

    private void count(String state) {
        meters.counter("shf.billing.webhook.events", "state", state).increment();
    }
}
