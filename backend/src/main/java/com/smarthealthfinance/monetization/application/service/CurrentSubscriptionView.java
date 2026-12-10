package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.dto.SubscriptionView;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/** A {@link SubscriptionView} do Workspace logo depois de uma ação de cobrança (mesma regra do {@code GetSubscription}). */
@Service
public class CurrentSubscriptionView {

    private final SubscriptionRepository subscriptions;
    private final SubscriptionViews views;
    private final Clock clock;

    public CurrentSubscriptionView(SubscriptionRepository subscriptions, SubscriptionViews views, Clock clock) {
        this.subscriptions = subscriptions;
        this.views = views;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public SubscriptionView of(WorkspaceId workspaceId) {
        Instant now = clock.instant();
        Optional<Subscription> current = subscriptions.findCurrent(workspaceId);
        boolean trialAvailable = current.isEmpty() && !subscriptions.trialUsed(workspaceId);
        return views.of(current.orElse(null), now, trialAvailable);
    }
}
