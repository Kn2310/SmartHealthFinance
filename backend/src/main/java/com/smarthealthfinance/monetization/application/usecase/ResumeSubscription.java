package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.dto.SubscriptionView;
import com.smarthealthfinance.monetization.application.exception.ProviderObjectNotFoundException;
import com.smarthealthfinance.monetization.application.exception.SubscriptionNotActiveException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ProviderSubscription;
import com.smarthealthfinance.monetization.application.service.CurrentSubscriptionView;
import com.smarthealthfinance.monetization.application.service.SubscriptionAccess;
import com.smarthealthfinance.monetization.application.service.SubscriptionSync;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.domain.valueobject.BillingIdempotencyKey;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.UUID;

/**
 * Desfazer o cancelamento (ADR-0047 §5.5): volta a {@code ACTIVE} se o ciclo ainda não terminou. Idempotente: já ativa
 * responde o mesmo estado. Qualquer outro estado, ou ciclo já encerrado, é 409.
 */
@Service
public class ResumeSubscription {

    private final SubscriptionAccess access;
    private final SubscriptionRepository subscriptions;
    private final BillingProvider provider;
    private final SubscriptionSync sync;
    private final CurrentSubscriptionView currentView;
    private final Clock clock;

    public ResumeSubscription(SubscriptionAccess access, SubscriptionRepository subscriptions,
                              BillingProvider provider, SubscriptionSync sync, CurrentSubscriptionView currentView,
                              Clock clock) {
        this.access = access;
        this.subscriptions = subscriptions;
        this.provider = provider;
        this.sync = sync;
        this.currentView = currentView;
        this.clock = clock;
    }

    public SubscriptionView execute(UUID workspaceId, String idempotencyKey) {
        SubscriptionAccess.Member member = access.requireMember(workspaceId);
        String providerKey = BillingIdempotencyKey.scoped(idempotencyKey, "resume", member.workspaceId());

        Subscription current = subscriptions.findCurrent(member.workspaceId())
                .filter(subscription -> subscription.providerSubscriptionId().isPresent())
                .orElseThrow(SubscriptionNotActiveException::new);
        if (current.status() == SubscriptionStatus.ACTIVE || current.status() == SubscriptionStatus.TRIALING) {
            return currentView.of(member.workspaceId());
        }
        if (current.status() != SubscriptionStatus.CANCELED || !clock.instant().isBefore(current.currentPeriodEnd())) {
            throw new SubscriptionNotActiveException();
        }
        ProviderSubscription snapshot;
        try {
            snapshot = provider.resume(current.providerSubscriptionId().orElseThrow(), providerKey);
        } catch (ProviderObjectNotFoundException e) {
            throw new SubscriptionNotActiveException();
        }
        sync.apply(snapshot, SubscriptionCause.RESUMED, null, member.userId(), member.workspaceId())
                .orElseThrow(SubscriptionNotActiveException::new);
        return currentView.of(member.workspaceId());
    }
}
