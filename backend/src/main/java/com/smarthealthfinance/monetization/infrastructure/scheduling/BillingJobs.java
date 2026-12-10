package com.smarthealthfinance.monetization.infrastructure.scheduling;

import com.smarthealthfinance.monetization.application.usecase.ProcessBillingWebhooks;
import com.smarthealthfinance.monetization.application.usecase.PurgeBillingWebhookEvents;
import com.smarthealthfinance.monetization.application.usecase.ReconcileSubscriptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Os jobs do billing (ADR-0047 §6.4, §6.7, §7): webhooks a cada 5 s, reconciliação a cada hora e retenção diária. Uma
 * falha fica só no log, com a classe do erro, e a execução seguinte tenta de novo. Desligáveis por
 * {@code shf.billing.jobs.enabled=false} (os testes chamam os casos de uso direto).
 */
@Component
@ConditionalOnProperty(prefix = "shf.billing.jobs", name = "enabled", havingValue = "true", matchIfMissing = true)
public class BillingJobs {

    private static final Logger log = LoggerFactory.getLogger(BillingJobs.class);

    private final ProcessBillingWebhooks processWebhooks;
    private final ReconcileSubscriptions reconcile;
    private final PurgeBillingWebhookEvents purge;

    public BillingJobs(ProcessBillingWebhooks processWebhooks, ReconcileSubscriptions reconcile,
                       PurgeBillingWebhookEvents purge) {
        this.processWebhooks = processWebhooks;
        this.reconcile = reconcile;
        this.purge = purge;
    }

    @Scheduled(fixedDelayString = "${shf.billing.webhook.interval-ms:5000}")
    public void processWebhooks() {
        try {
            while (processWebhooks.execute() >= ProcessBillingWebhooks.BATCH_LIMIT) {
                // continua até sobrar menos que um lote cheio
            }
        } catch (RuntimeException e) {
            log.warn("Billing webhook job failed error={}", e.getClass().getSimpleName());
        }
    }

    @Scheduled(cron = "${shf.billing.reconciliation.cron:0 35 * * * *}",
            zone = "${shf.overview.zone:America/Sao_Paulo}")
    public void reconcile() {
        try {
            reconcile.execute();
        } catch (RuntimeException e) {
            log.warn("Billing reconciliation failed error={}", e.getClass().getSimpleName());
        }
    }

    @Scheduled(cron = "${shf.billing.jobs.purge-cron:0 40 3 * * *}", zone = "${shf.overview.zone:America/Sao_Paulo}")
    public void purgeWebhookEvents() {
        try {
            purge.execute();
        } catch (RuntimeException e) {
            log.warn("Billing webhook purge failed error={}", e.getClass().getSimpleName());
        }
    }
}
