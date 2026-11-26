package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.service.SubscriptionEvents;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.model.SubscriptionAuditEntry;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionAuditLog;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.shared.domain.UuidV7;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Job de expiração (ADR-0046 §7): move para {@code EXPIRED} o que passou do fim do trial ou do ciclo cancelado
 * ({@code currentPeriodEnd}) ou da carência ({@code graceEndsAt}), com auditoria e eventos. Idempotente: uma linha já
 * expirada não é devolvida pela varredura, e o lock otimista barra duas instâncias na mesma linha. O atraso do job não
 * concede nada a mais, porque os entitlements já são resolvidos pelas datas.
 */
@Service
public class ExpireSubscriptions {

    /** Linhas por execução; o que sobrar fica para a execução seguinte. */
    public static final int BATCH_LIMIT = 500;

    private static final Logger log = LoggerFactory.getLogger(ExpireSubscriptions.class);

    private final SubscriptionRepository subscriptions;
    private final SubscriptionAuditLog audit;
    private final SubscriptionEvents events;
    private final Clock clock;
    private final MeterRegistry meters;

    public ExpireSubscriptions(SubscriptionRepository subscriptions, SubscriptionAuditLog audit,
                               SubscriptionEvents events, Clock clock, MeterRegistry meters) {
        this.subscriptions = subscriptions;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
        this.meters = meters;
    }

    /** @return quantas assinaturas expiraram */
    @Transactional
    public int execute() {
        Instant now = clock.instant();
        List<Subscription> due = subscriptions.findDue(now, BATCH_LIMIT);
        int expired = 0;
        for (Subscription subscription : due) {
            SubscriptionStatus previous = subscription.status();
            SubscriptionCause cause = previous == SubscriptionStatus.PAST_DUE ? SubscriptionCause.GRACE_ENDED
                    : SubscriptionCause.PERIOD_ENDED;
            if (!subscription.expire(now)) {
                continue;
            }
            subscriptions.save(subscription);
            audit.append(new SubscriptionAuditEntry(UuidV7.generate(now), subscription, previous, cause, null, now));
            events.subscriptionChanged(subscription, previous, cause);
            events.entitlementsChanged(subscription, Plan.FREE, now);
            expired++;
        }
        if (expired > 0) {
            meters.counter("shf.subscriptions.expired").increment(expired);
        }
        log.info("Subscriptions expired count={}", expired);
        return expired;
    }
}
