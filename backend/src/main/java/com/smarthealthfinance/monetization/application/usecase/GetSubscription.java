package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.dto.SubscriptionView;
import com.smarthealthfinance.monetization.application.service.SubscriptionAccess;
import com.smarthealthfinance.monetization.application.service.SubscriptionViews;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** O plano, o estado e os entitlements do Workspace (ADR-0046 §5). Qualquer membro lê. */
@Service
public class GetSubscription {

    private final SubscriptionAccess access;
    private final SubscriptionRepository subscriptions;
    private final SubscriptionViews views;
    private final Clock clock;

    public GetSubscription(SubscriptionAccess access, SubscriptionRepository subscriptions, SubscriptionViews views,
                           Clock clock) {
        this.access = access;
        this.subscriptions = subscriptions;
        this.views = views;
        this.clock = clock;
    }

    /** @throws com.smarthealthfinance.identity.application.exception.WorkspaceNotFoundException sem membership */
    @Transactional(readOnly = true)
    public SubscriptionView execute(UUID workspaceId) {
        SubscriptionAccess.Member member = access.requireMember(workspaceId);
        Instant now = clock.instant();
        Optional<Subscription> current = subscriptions.findCurrent(member.workspaceId());
        boolean trialAvailable = current.isEmpty() && !subscriptions.trialUsed(member.workspaceId());
        return views.of(current.orElse(null), now, trialAvailable);
    }
}
