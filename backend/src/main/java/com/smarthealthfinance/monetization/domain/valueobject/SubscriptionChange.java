package com.smarthealthfinance.monetization.domain.valueobject;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;

/**
 * Resultado de aplicar o que o provedor diz: se algo mudou e o estado de antes (o que a auditoria e a causa precisam).
 *
 * @param previousPendingPlan nulo se não havia downgrade agendado
 */
public record SubscriptionChange(boolean changed, SubscriptionStatus previousStatus, Plan previousPlan,
                                 Plan previousPendingPlan) {

    public static SubscriptionChange unchanged(SubscriptionStatus status, Plan plan, Plan pendingPlan) {
        return new SubscriptionChange(false, status, plan, pendingPlan);
    }
}
