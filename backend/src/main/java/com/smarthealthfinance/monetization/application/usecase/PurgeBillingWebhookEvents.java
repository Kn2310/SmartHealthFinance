package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.domain.repository.BillingWebhookEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;

/**
 * Retenção dos webhooks (ADR-0047 §6.7): apaga os processados e ignorados há mais de 90 dias. Os {@code FAILED} ficam
 * para investigação. A auditoria da assinatura segue os 5 anos (ADR-0045 §11).
 */
@Service
public class PurgeBillingWebhookEvents {

    public static final Duration RETENTION = Duration.ofDays(90);

    private static final Logger log = LoggerFactory.getLogger(PurgeBillingWebhookEvents.class);

    private final BillingWebhookEvents events;
    private final Clock clock;

    public PurgeBillingWebhookEvents(BillingWebhookEvents events, Clock clock) {
        this.events = events;
        this.clock = clock;
    }

    /** @return quantos eventos foram apagados */
    @Transactional
    public int execute() {
        int deleted = events.deleteProcessedBefore(clock.instant().minus(RETENTION));
        log.info("Billing webhook events purged count={}", deleted);
        return deleted;
    }
}
