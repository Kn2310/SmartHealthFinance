package com.smarthealthfinance.monetization.application.dto;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;

import java.time.Instant;

/**
 * O plano do Workspace como a API mostra (ADR-0046 §5). Plano, estado e datas são os efetivos em {@code now}: uma
 * assinatura com o prazo vencido e ainda não expirada pelo job aparece como Free.
 *
 * @param status    nulo no Free
 * @param trialDays dias do trial opt-in do catálogo (0 se não houver)
 */
public record SubscriptionView(Plan plan, SubscriptionStatus status, Instant currentPeriodEnd, Instant graceEndsAt,
                               boolean cancelAtPeriodEnd, Plan pendingPlan, boolean trialAvailable, int trialDays,
                               Entitlements entitlements) {
}
