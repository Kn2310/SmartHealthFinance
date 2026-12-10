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

import java.util.UUID;

/**
 * Cancelar no fim do ciclo (ADR-0047 §5.5): {@code CANCELED} com direito até {@code currentPeriodEnd}, sem reembolso.
 * Idempotente: já cancelada responde o mesmo estado. Cancela a assinatura do provedor ativa ou em trial (o direito vai até
 * o fim do trial); qualquer outro estado, inclusive PAST_DUE, é 409.
 */
@Service
public class CancelSubscription {

    private final SubscriptionAccess access;
    private final SubscriptionRepository subscriptions;
    private final BillingProvider provider;
    private final SubscriptionSync sync;
    private final CurrentSubscriptionView currentView;

    public CancelSubscription(SubscriptionAccess access, SubscriptionRepository subscriptions,
                              BillingProvider provider, SubscriptionSync sync, CurrentSubscriptionView currentView) {
        this.access = access;
        this.subscriptions = subscriptions;
        this.provider = provider;
        this.sync = sync;
        this.currentView = currentView;
    }

    public SubscriptionView execute(UUID workspaceId, String idempotencyKey) {
        SubscriptionAccess.Member member = access.requireMember(workspaceId);
        String providerKey = BillingIdempotencyKey.scoped(idempotencyKey, "cancel", member.workspaceId());

        Subscription current = subscriptions.findCurrent(member.workspaceId())
                .filter(subscription -> subscription.providerSubscriptionId().isPresent())
                .orElseThrow(SubscriptionNotActiveException::new);
        if (current.status() == SubscriptionStatus.CANCELED) {
            return currentView.of(member.workspaceId());
        }
        if (current.status() != SubscriptionStatus.ACTIVE && current.status() != SubscriptionStatus.TRIALING) {
            throw new SubscriptionNotActiveException();
        }
        ProviderSubscription snapshot;
        try {
            snapshot = provider.cancelAtPeriodEnd(current.providerSubscriptionId().orElseThrow(), providerKey);
        } catch (ProviderObjectNotFoundException e) {
            throw new SubscriptionNotActiveException();
        }
        sync.apply(snapshot, SubscriptionCause.CANCEL_REQUESTED, null, member.userId(), member.workspaceId())
                .orElseThrow(SubscriptionNotActiveException::new);
        return currentView.of(member.workspaceId());
    }
}
