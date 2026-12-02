package com.smarthealthfinance.monetization.domain.service;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;

import java.time.Instant;

/**
 * Resolução determinística dos entitlements (ADR-0046 §2): assinatura vigente + instante + catálogo. As datas decidem,
 * não o estado gravado: passou o fim do trial, do ciclo cancelado ou da carência, é Free, mesmo antes de o job gravar
 * {@code EXPIRED}. ACTIVE vale enquanto o provedor o mantiver. Nunca concede além do prazo por atraso do job.
 */
public final class EntitlementResolver {

    private EntitlementResolver() {
    }

    /** @param subscription a assinatura vigente do Workspace, ou nulo */
    public static Entitlements resolve(PlanCatalog catalog, Subscription subscription, Instant now) {
        if (subscription == null || !subscription.grantsAccess(now)) {
            return catalog.entitlements(Plan.FREE, null);
        }
        return catalog.entitlements(subscription.plan(), subscription.status());
    }
}
