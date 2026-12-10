package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.dto.SubscriptionView;
import com.smarthealthfinance.monetization.application.exception.ProviderObjectNotFoundException;
import com.smarthealthfinance.monetization.application.exception.SubscriptionNotActiveException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ChangeMode;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ProviderSubscription;
import com.smarthealthfinance.monetization.application.service.CurrentSubscriptionView;
import com.smarthealthfinance.monetization.application.service.SubscriptionAccess;
import com.smarthealthfinance.monetization.application.service.SubscriptionSync;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.domain.valueobject.BillingIdempotencyKey;
import com.smarthealthfinance.shared.domain.InvalidValueException;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Trocar de plano (ADR-0047 §5.4). Upgrade (Plus para Pro): imediato, com a diferença cobrada pelo provedor; o plano só
 * muda quando o provedor confirma. Downgrade (Pro para Plus): agendado para o fim do ciclo ({@code pendingPlan}).
 * Repetir o plano atual não muda nada. Só vale numa assinatura paga ativa; qualquer outro estado é 409.
 */
@Service
public class ChangePlan {

    private final SubscriptionAccess access;
    private final SubscriptionRepository subscriptions;
    private final BillingProvider provider;
    private final SubscriptionSync sync;
    private final CurrentSubscriptionView currentView;

    public ChangePlan(SubscriptionAccess access, SubscriptionRepository subscriptions, BillingProvider provider,
                      SubscriptionSync sync, CurrentSubscriptionView currentView) {
        this.access = access;
        this.subscriptions = subscriptions;
        this.provider = provider;
        this.sync = sync;
        this.currentView = currentView;
    }

    /**
     * @throws com.smarthealthfinance.identity.application.exception.WorkspaceNotFoundException sem membership
     * @throws SubscriptionNotActiveException sem assinatura paga ativa
     * @throws com.smarthealthfinance.monetization.application.exception.BillingUnavailableException provedor fora
     */
    public SubscriptionView execute(UUID workspaceId, Plan target, String idempotencyKey) {
        SubscriptionAccess.Member member = access.requireMember(workspaceId);
        if (target == null || target == Plan.FREE) {
            throw new InvalidValueException("plan", "NOT_PURCHASABLE");
        }
        String providerKey = BillingIdempotencyKey.scoped(idempotencyKey, "plan", member.workspaceId());

        Subscription current = subscriptions.findCurrent(member.workspaceId())
                .filter(ChangePlan::paidAndActive).orElseThrow(SubscriptionNotActiveException::new);
        if (target == current.plan() || current.pendingPlan().filter(target::equals).isPresent()) {
            return currentView.of(member.workspaceId());
        }

        // No trial não há período pago a preservar: upgrade e downgrade valem já, sem prorata nem cobrança.
        boolean immediate = target.compareTo(current.plan()) > 0 || current.status() == SubscriptionStatus.TRIALING;
        ChangeMode mode = immediate ? ChangeMode.IMMEDIATE : ChangeMode.AT_PERIOD_END;
        SubscriptionCause cause = immediate ? SubscriptionCause.PLAN_CHANGED : SubscriptionCause.DOWNGRADE_SCHEDULED;
        ProviderSubscription snapshot;
        try {
            snapshot = provider.changePlan(current.providerSubscriptionId().orElseThrow(), target, mode, providerKey);
        } catch (ProviderObjectNotFoundException e) {
            throw new SubscriptionNotActiveException();
        }
        sync.apply(snapshot, cause, null, member.userId(), member.workspaceId())
                .orElseThrow(SubscriptionNotActiveException::new);
        return currentView.of(member.workspaceId());
    }

    /** Assinatura do provedor ativa ou em trial (o trial opt-in sem provedor e o suporte não trocam de plano por aqui). */
    private static boolean paidAndActive(Subscription subscription) {
        return subscription.providerSubscriptionId().isPresent() && (subscription.status() == SubscriptionStatus.ACTIVE
                || subscription.status() == SubscriptionStatus.TRIALING);
    }
}
