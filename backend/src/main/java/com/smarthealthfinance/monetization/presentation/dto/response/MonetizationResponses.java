package com.smarthealthfinance.monetization.presentation.dto.response;

import com.smarthealthfinance.monetization.application.dto.SubscriptionView;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.PlanSpec;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import com.smarthealthfinance.monetization.domain.valueobject.InsightsAllowance;
import com.smarthealthfinance.shared.presentation.money.MoneyDto;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

/**
 * Contratos da API de monetização (ADR-0046 §5). {@code monthlyInputTokens} nunca sai: é detalhe de custo, não da
 * pessoa. Planos, estados e chaves viajam como texto.
 */
public final class MonetizationResponses {

    private MonetizationResponses() {
    }

    /** Limites do Copilot visíveis à pessoa; nulo no plano sem Copilot. */
    @Schema(name = "CopilotEntitlement")
    public record CopilotEntitlementDto(int dailyQuestions, int monthlyQuestions, int ratePerMinute) {

        static CopilotEntitlementDto of(CopilotAllowance allowance) {
            return allowance == null ? null : new CopilotEntitlementDto(allowance.dailyQuestions(),
                    allowance.monthlyQuestions(), allowance.ratePerMinute());
        }
    }

    /** {@code visibleLimit} e {@code riskAlertBonus} só quando {@code full} é falso. */
    @Schema(name = "InsightsEntitlement")
    public record InsightsEntitlementDto(boolean full, Integer visibleLimit, Integer riskAlertBonus) {

        static InsightsEntitlementDto of(InsightsAllowance allowance) {
            return new InsightsEntitlementDto(allowance.full(), allowance.visibleLimit(), allowance.riskAlertBonus());
        }
    }

    @Schema(name = "PlanEntitlements")
    public record EntitlementsDto(CopilotEntitlementDto copilot, InsightsEntitlementDto insights,
                                  boolean openFinance) {

        static EntitlementsDto of(Entitlements entitlements) {
            return new EntitlementsDto(CopilotEntitlementDto.of(entitlements.copilot()),
                    InsightsEntitlementDto.of(entitlements.insights()), entitlements.openFinance());
        }
    }

    @Schema(name = "SubscriptionTrial")
    public record TrialDto(boolean available, int days) {
    }

    /**
     * @param plan   {@code FREE}, {@code PLUS} ou {@code PRO}
     * @param status {@code TRIALING}, {@code ACTIVE}, {@code PAST_DUE} ou {@code CANCELED}; nulo no Free
     */
    @Schema(name = "SubscriptionView")
    public record SubscriptionResponse(String plan, String status, Instant currentPeriodEnd, Instant graceEndsAt,
                                       boolean cancelAtPeriodEnd, String pendingPlan, TrialDto trial,
                                       EntitlementsDto entitlements, String catalogVersion, boolean provisional) {

        public static SubscriptionResponse from(SubscriptionView view) {
            Entitlements entitlements = view.entitlements();
            return new SubscriptionResponse(view.plan().name(), view.status() == null ? null : view.status().name(),
                    view.currentPeriodEnd(), view.graceEndsAt(), view.cancelAtPeriodEnd(),
                    view.pendingPlan() == null ? null : view.pendingPlan().name(),
                    new TrialDto(view.trialAvailable(), view.trialDays()), EntitlementsDto.of(entitlements),
                    entitlements.catalogVersion(), entitlements.provisional());
        }
    }

    /** @param trialDays dias do trial opt-in; nulo nos planos sem trial */
    @Schema(name = "PlanDescription")
    public record PlanDto(String plan, MoneyDto price, Integer trialDays, EntitlementsDto entitlements) {

        static PlanDto of(PlanSpec spec, String currency) {
            Entitlements entitlements = new Entitlements(spec.plan(), null, "", false, spec.copilot(),
                    spec.insights(), spec.openFinance());
            return new PlanDto(spec.plan().name(), MoneyDto.of(spec.price(), currency), spec.trialDays(),
                    EntitlementsDto.of(entitlements));
        }
    }

    @Schema(name = "PlanCatalog")
    public record PlanCatalogResponse(String version, boolean provisional, List<PlanDto> plans) {

        public static PlanCatalogResponse from(PlanCatalog catalog) {
            return new PlanCatalogResponse(catalog.version(), catalog.provisional(),
                    catalog.specs().stream().map(spec -> PlanDto.of(spec, catalog.currency())).toList());
        }
    }
}
