package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.dto.SubscriptionView;
import com.smarthealthfinance.monetization.application.exception.TrialNotAvailableException;
import com.smarthealthfinance.monetization.application.service.SubscriptionAccess;
import com.smarthealthfinance.monetization.application.service.SubscriptionEvents;
import com.smarthealthfinance.monetization.application.service.SubscriptionViews;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.PlanSpec;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.model.SubscriptionAuditEntry;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionAuditLog;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionId;
import com.smarthealthfinance.shared.domain.UuidV7;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Trial opt-in do plano do catálogo, uma vez por Workspace, sem cartão e sem provedor (ADR-0045 §6, ADR-0046 §5).
 * Idempotente pelo estado: já em trial vigente responde o mesmo plano ({@code created=false}); trial usado ou outra
 * assinatura vigente é {@link TrialNotAvailableException}. Dois pedidos simultâneos colidem no índice único do banco
 * ({@code INSERT ... ON CONFLICT DO NOTHING}): o perdedor relê e responde como o repetido.
 */
@Service
public class StartTrial {

    private static final Logger log = LoggerFactory.getLogger(StartTrial.class);

    /** @param created verdadeiro se este pedido criou o trial (201); falso se já estava em trial (200) */
    public record Result(SubscriptionView view, boolean created) {
    }

    private final SubscriptionAccess access;
    private final SubscriptionRepository subscriptions;
    private final SubscriptionAuditLog audit;
    private final SubscriptionEvents events;
    private final SubscriptionViews views;
    private final PlanCatalog catalog;
    private final Clock clock;
    private final MeterRegistry meters;

    public StartTrial(SubscriptionAccess access, SubscriptionRepository subscriptions, SubscriptionAuditLog audit,
                      SubscriptionEvents events, SubscriptionViews views, PlanCatalog catalog, Clock clock,
                      MeterRegistry meters) {
        this.access = access;
        this.subscriptions = subscriptions;
        this.audit = audit;
        this.events = events;
        this.views = views;
        this.catalog = catalog;
        this.clock = clock;
        this.meters = meters;
    }

    /**
     * @throws com.smarthealthfinance.identity.application.exception.WorkspaceNotFoundException sem membership
     * @throws TrialNotAvailableException trial já usado ou assinatura vigente
     */
    @Transactional
    public Result execute(UUID workspaceId) {
        SubscriptionAccess.Member member = access.requireMember(workspaceId);
        Instant now = clock.instant();

        Optional<Subscription> current = subscriptions.findCurrent(member.workspaceId());
        if (current.isPresent()) {
            return repeated(current.get(), now);
        }
        if (subscriptions.trialUsed(member.workspaceId())) {
            // Um pedido simultâneo pode ter commitado entre as duas leituras: com a linha vigente, é o mesmo trial.
            return repeated(subscriptions.findCurrent(member.workspaceId())
                    .orElseThrow(TrialNotAvailableException::new), now);
        }

        PlanSpec trial = catalog.trialPlan().orElseThrow(TrialNotAvailableException::new);
        Subscription trialing = Subscription.startTrial(SubscriptionId.generate(now), member.workspaceId(),
                member.userId(), trial.plan(), catalog.version(), trial.trialDays(), now);
        if (!subscriptions.addIfAbsent(trialing)) {
            // Perdeu a corrida: o outro pedido já commitou a assinatura (READ COMMITTED enxerga na releitura).
            return repeated(subscriptions.findCurrent(member.workspaceId())
                    .orElseThrow(TrialNotAvailableException::new), now);
        }

        audit.append(new SubscriptionAuditEntry(UuidV7.generate(now), trialing, null, SubscriptionCause.TRIAL_STARTED,
                member.userId(), now));
        events.subscriptionChanged(trialing, null, SubscriptionCause.TRIAL_STARTED);
        events.entitlementsChanged(trialing, trialing.plan(), now);
        meters.counter("shf.subscriptions.trials.started").increment();
        log.info("Trial started subscriptionId={} workspaceId={} plan={}", trialing.id(), member.workspaceId(),
                trialing.plan());
        return new Result(views.of(trialing, now, false), true);
    }

    /** Um trial vigente responde o mesmo (200); qualquer outra assinatura, ou trial vencido, não permite outro. */
    private Result repeated(Subscription existing, Instant now) {
        boolean runningTrial = existing.origin() == SubscriptionOrigin.TRIAL
                && existing.status() == SubscriptionStatus.TRIALING && existing.grantsAccess(now);
        if (!runningTrial) {
            throw new TrialNotAvailableException();
        }
        return new Result(views.of(existing, now, false), false);
    }
}
