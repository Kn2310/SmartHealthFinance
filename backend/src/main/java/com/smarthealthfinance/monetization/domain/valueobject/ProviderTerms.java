package com.smarthealthfinance.monetization.domain.valueobject;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.shared.domain.Money;

import java.time.Instant;
import java.util.Objects;

/**
 * O que o provedor diz da assinatura, já traduzido para o vocabulário do domínio: o estado alvo (por
 * {@code ProviderStateMapping}), o plano, o ciclo, o cancelamento no fim do ciclo, o downgrade agendado e o preço cobrado.
 *
 * @param pendingPlan nulo se não há downgrade agendado
 * @param price       nulo se o provedor não informou (a assinatura mantém o que já tinha)
 */
public record ProviderTerms(SubscriptionStatus status, Plan plan, Instant periodStart, Instant periodEnd,
                            boolean cancelAtPeriodEnd, Plan pendingPlan, Money price) {

    public ProviderTerms {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(periodStart, "periodStart");
        Objects.requireNonNull(periodEnd, "periodEnd");
    }
}
