package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.exception.InvalidWebhookException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ProviderEvent;
import com.smarthealthfinance.monetization.domain.model.BillingWebhookEvent;
import com.smarthealthfinance.monetization.domain.repository.BillingWebhookEvents;
import com.smarthealthfinance.shared.domain.UuidV7;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;

/**
 * Recebimento do webhook (ADR-0047 §6.2, §6.3): verifica a assinatura do corpo cru, recusa {@code livemode} e grava o
 * evento (sem o corpo) para o job processar depois. Responde rápido e sempre igual para um evento repetido. Nenhum corpo
 * vai para o log; o id do evento só em debug.
 */
@Service
public class ReceiveBillingWebhook {

    private static final Logger log = LoggerFactory.getLogger(ReceiveBillingWebhook.class);

    private final BillingProvider provider;
    private final BillingWebhookEvents events;
    private final Clock clock;
    private final MeterRegistry meters;

    public ReceiveBillingWebhook(BillingProvider provider, BillingWebhookEvents events, Clock clock,
                                 MeterRegistry meters) {
        this.provider = provider;
        this.events = events;
        this.clock = clock;
        this.meters = meters;
    }

    /**
     * @return true se o evento é novo; false se já estava gravado (entrega repetida)
     * @throws InvalidWebhookException assinatura inválida ou ausente, corpo ilegível ou {@code livemode}
     */
    public boolean execute(byte[] rawBody, String signatureHeader) {
        ProviderEvent event;
        try {
            event = provider.verifyAndParse(rawBody, signatureHeader);
        } catch (InvalidWebhookException e) {
            if (e.reason() == InvalidWebhookException.Reason.BAD_SIGNATURE) {
                meters.counter("shf.billing.webhook.invalid_signature").increment();
            }
            log.warn("Billing webhook rejected reason={}", e.reason());
            throw e;
        }
        if (event.livemode()) {
            // Só sandbox na Parte C: um evento de produção nunca é gravado nem processado (ADR-0047 §3).
            meters.counter("shf.billing.webhook.livemode_rejected").increment();
            log.warn("Billing webhook rejected reason={}", InvalidWebhookException.Reason.LIVEMODE);
            throw new InvalidWebhookException(InvalidWebhookException.Reason.LIVEMODE);
        }
        Instant now = clock.instant();
        boolean stored = events.addIfAbsent(BillingWebhookEvent.received(UuidV7.generate(now), provider.code(),
                event.id(), event.type(), event.objectRef(), event.livemode(), now));
        meters.counter("shf.billing.webhook.events", "state", stored ? "received" : "duplicate").increment();
        log.debug("Billing webhook stored eventId={} type={} duplicate={}", event.id(), event.type(), !stored);
        return stored;
    }
}
