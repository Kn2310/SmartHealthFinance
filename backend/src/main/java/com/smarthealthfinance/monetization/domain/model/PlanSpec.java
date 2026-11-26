package com.smarthealthfinance.monetization.domain.model;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.InsightsAllowance;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Um plano do catálogo (ADR-0045 §2, §7). {@code price} é mensal, em reais, com 2 casas; {@code copilot} nulo = sem a
 * chave {@code COPILOT}; {@code trialDays} só no plano que tem trial (nulo nos demais).
 */
public record PlanSpec(Plan plan, BigDecimal price, CopilotAllowance copilot, InsightsAllowance insights,
                       boolean openFinance, Integer trialDays) {

    public PlanSpec {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(price, "price");
        Objects.requireNonNull(insights, "insights");
        if (price.signum() < 0 || price.scale() != 2) {
            throw new IllegalArgumentException("price must be a non-negative decimal with 2 places");
        }
        if (trialDays != null && trialDays <= 0) {
            throw new IllegalArgumentException("trialDays must be positive");
        }
    }
}
