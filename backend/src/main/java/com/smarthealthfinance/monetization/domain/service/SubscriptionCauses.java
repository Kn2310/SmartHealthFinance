package com.smarthealthfinance.monetization.domain.service;

import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionChange;

/**
 * A causa de uma mudança que veio do provedor (webhook), deduzida do antes e do depois (ADR-0047 §9). As ações do
 * usuário e a reconciliação informam a própria causa; esta função só serve ao webhook, que não sabe o motivo.
 */
public final class SubscriptionCauses {

    private SubscriptionCauses() {
    }

    public static SubscriptionCause forProviderChange(SubscriptionChange change, Subscription after) {
        SubscriptionStatus before = change.previousStatus();
        SubscriptionStatus now = after.status();
        if (now == SubscriptionStatus.EXPIRED) {
            return SubscriptionCause.PROVIDER;
        }
        if (now == SubscriptionStatus.PAST_DUE && before != SubscriptionStatus.PAST_DUE) {
            return SubscriptionCause.PAYMENT_FAILED;
        }
        if (now == SubscriptionStatus.CANCELED && before != SubscriptionStatus.CANCELED) {
            return SubscriptionCause.CANCEL_REQUESTED;
        }
        if (before == SubscriptionStatus.PAST_DUE && now == SubscriptionStatus.ACTIVE) {
            return SubscriptionCause.PAYMENT_RECOVERED;
        }
        if (before == SubscriptionStatus.CANCELED
                && (now == SubscriptionStatus.ACTIVE || now == SubscriptionStatus.TRIALING)) {
            return SubscriptionCause.RESUMED;
        }
        if (after.plan() != change.previousPlan()) {
            return SubscriptionCause.PLAN_CHANGED;
        }
        if (change.previousPendingPlan() == null && after.pendingPlan().isPresent()) {
            return SubscriptionCause.DOWNGRADE_SCHEDULED;
        }
        return SubscriptionCause.PROVIDER;
    }
}
