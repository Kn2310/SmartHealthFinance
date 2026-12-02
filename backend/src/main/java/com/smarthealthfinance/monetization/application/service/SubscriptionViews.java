package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.monetization.application.dto.SubscriptionView;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.PlanSpec;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import org.springframework.stereotype.Service;

import java.time.Instant;

/** Monta a {@link SubscriptionView} com os valores efetivos em {@code now} (ADR-0046 §2, §5). */
@Service
public class SubscriptionViews {

    private final SubscriptionEntitlements entitlements;
    private final PlanCatalog catalog;

    public SubscriptionViews(SubscriptionEntitlements entitlements, PlanCatalog catalog) {
        this.entitlements = entitlements;
        this.catalog = catalog;
    }

    /**
     * @param current        a assinatura vigente gravada, ou nulo
     * @param trialAvailable o Workspace pode iniciar o trial agora
     */
    public SubscriptionView of(Subscription current, Instant now, boolean trialAvailable) {
        Entitlements resolved = entitlements.resolve(current, now);
        boolean effective = current != null && current.grantsAccess(now);
        int trialDays = catalog.trialPlan().map(PlanSpec::trialDays).orElse(0);
        return new SubscriptionView(resolved.plan(), resolved.status(),
                effective ? current.currentPeriodEnd() : null,
                effective ? current.graceEndsAt().orElse(null) : null,
                effective && current.cancelAtPeriodEnd(),
                effective ? current.pendingPlan().orElse(null) : null,
                trialAvailable, trialDays, resolved);
    }

    /** O plano efetivo que a assinatura concede em {@code now} (Free se vencida). */
    public static Plan effectivePlan(Subscription current, Instant now) {
        return current != null && current.grantsAccess(now) ? current.plan() : Plan.FREE;
    }
}
