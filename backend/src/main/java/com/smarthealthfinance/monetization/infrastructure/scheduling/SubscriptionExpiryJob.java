package com.smarthealthfinance.monetization.infrastructure.scheduling;

import com.smarthealthfinance.monetization.application.usecase.ExpireSubscriptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Expiração horária das assinaturas vencidas (ADR-0046 §7), no fuso de negócio. Repete em lotes até esgotar. Uma falha
 * (lock otimista entre instâncias, banco fora) fica só no log, com a classe do erro, e a hora seguinte tenta de novo.
 */
@Component
public class SubscriptionExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionExpiryJob.class);

    private final ExpireSubscriptions expire;

    public SubscriptionExpiryJob(ExpireSubscriptions expire) {
        this.expire = expire;
    }

    @Scheduled(cron = "${shf.monetization.expiry.cron:0 5 * * * *}", zone = "${shf.overview.zone:America/Sao_Paulo}")
    public void expireDue() {
        try {
            while (expire.execute() >= ExpireSubscriptions.BATCH_LIMIT) {
                // continua até sobrar menos que um lote cheio
            }
        } catch (RuntimeException e) {
            log.warn("Subscription expiry failed error={}", e.getClass().getSimpleName());
        }
    }
}
