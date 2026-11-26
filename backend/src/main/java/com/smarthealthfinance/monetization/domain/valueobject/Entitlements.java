package com.smarthealthfinance.monetization.domain.valueobject;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;

import java.util.Objects;

/**
 * Snapshot imutável do que um Workspace pode usar (ADR-0046 §2).
 *
 * @param status      estado da assinatura vigente; nulo no Free (e no Plus implícito da flag de transição)
 * @param provisional o catálogo marca os próprios números como não calibrados
 * @param copilot     nulo = sem a chave {@code COPILOT}
 */
public record Entitlements(Plan plan, SubscriptionStatus status, String catalogVersion, boolean provisional,
                           CopilotAllowance copilot, InsightsAllowance insights, boolean openFinance) {

    public Entitlements {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(catalogVersion, "catalogVersion");
        Objects.requireNonNull(insights, "insights");
    }

    public boolean hasCopilot() {
        return copilot != null;
    }
}
