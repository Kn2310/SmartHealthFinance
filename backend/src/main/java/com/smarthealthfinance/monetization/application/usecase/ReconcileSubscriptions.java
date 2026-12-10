package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.exception.BillingSyncException;
import com.smarthealthfinance.monetization.application.exception.BillingUnavailableException;
import com.smarthealthfinance.monetization.application.exception.ProviderObjectNotFoundException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ProviderSubscription;
import com.smarthealthfinance.monetization.application.service.SubscriptionSync;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Reconciliação horária (ADR-0047 §7): compara com o provedor cada assinatura {@code PROVIDER} não expirada e aplica o
 * snapshot quando há divergência, auditada com a causa {@code RECONCILED}. Uma falha do provedor pula a rodada inteira
 * sem mudar nada. Nunca cria assinatura: só confere as que já existem. Cada assinatura é aplicada numa transação própria.
 */
@Service
public class ReconcileSubscriptions {

    /** Assinaturas por página da varredura. */
    public static final int PAGE_SIZE = 100;

    private static final Logger log = LoggerFactory.getLogger(ReconcileSubscriptions.class);

    /** @param skipped o provedor falhou e a rodada parou */
    public record Summary(int checked, int diverged, boolean skipped) {
    }

    private final SubscriptionRepository subscriptions;
    private final BillingProvider provider;
    private final SubscriptionSync sync;
    private final MeterRegistry meters;

    public ReconcileSubscriptions(SubscriptionRepository subscriptions, BillingProvider provider,
                                  SubscriptionSync sync, MeterRegistry meters) {
        this.subscriptions = subscriptions;
        this.provider = provider;
        this.sync = sync;
        this.meters = meters;
    }

    public Summary execute() {
        int checked = 0;
        int diverged = 0;
        UUID after = null;
        while (true) {
            List<Subscription> page = subscriptions.findReconcilable(provider.code(), after, PAGE_SIZE);
            for (Subscription row : page) {
                after = row.id().value();
                ProviderSubscription snapshot;
                try {
                    snapshot = provider.fetch(row.providerSubscriptionId().orElseThrow());
                } catch (BillingUnavailableException e) {
                    meters.counter("shf.billing.reconciliation.runs", "result", "skipped").increment();
                    log.warn("Billing reconciliation skipped: provider unavailable checked={}", checked);
                    return new Summary(checked, diverged, true);
                } catch (ProviderObjectNotFoundException e) {
                    log.warn("Billing reconciliation: provider has no such subscription subscriptionId={}",
                            row.id());
                    continue;
                }
                checked++;
                try {
                    boolean changed = sync.apply(snapshot, SubscriptionCause.RECONCILED, null, null, null)
                            .map(SubscriptionSync.Applied::changed).orElse(false);
                    if (changed) {
                        diverged++;
                        meters.counter("shf.billing.reconciliation.divergences").increment();
                    }
                } catch (BillingSyncException e) {
                    log.warn("Billing reconciliation rejected subscriptionId={} code={}", row.id(), e.code());
                }
            }
            if (page.size() < PAGE_SIZE) {
                break;
            }
        }
        meters.counter("shf.billing.reconciliation.runs", "result", "completed").increment();
        log.info("Billing reconciliation done checked={} diverged={}", checked, diverged);
        return new Summary(checked, diverged, false);
    }
}
