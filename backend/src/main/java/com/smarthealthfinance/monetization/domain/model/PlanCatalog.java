package com.smarthealthfinance.monetization.domain.model;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Catálogo versionado de planos (ADR-0045 §2, ADR-0046 §3). Mudar um número é uma nova versão do catálogo.
 * {@code provisional}: os números ainda não foram calibrados pelo custo real.
 */
public final class PlanCatalog {

    private final String version;
    private final boolean provisional;
    private final String currency;
    private final Map<Plan, PlanSpec> plans;

    public PlanCatalog(String version, boolean provisional, String currency, List<PlanSpec> specs) {
        this.version = Objects.requireNonNull(version, "version");
        this.provisional = provisional;
        this.currency = Objects.requireNonNull(currency, "currency");
        if (version.isBlank() || currency.length() != 3) {
            throw new IllegalArgumentException("catalog needs a version and a 3-letter currency");
        }
        Map<Plan, PlanSpec> byPlan = new EnumMap<>(Plan.class);
        for (PlanSpec spec : specs) {
            if (byPlan.put(spec.plan(), spec) != null) {
                throw new IllegalArgumentException("duplicate plan " + spec.plan());
            }
        }
        for (Plan plan : Plan.values()) {
            if (!byPlan.containsKey(plan)) {
                throw new IllegalArgumentException("missing plan " + plan);
            }
        }
        PlanSpec free = byPlan.get(Plan.FREE);
        if (free.copilot() != null || free.insights().full() || free.price().signum() != 0) {
            throw new IllegalArgumentException("FREE has no copilot, limited insights and no price");
        }
        for (PlanSpec spec : byPlan.values()) {
            CopilotAllowance copilot = spec.copilot();
            if (copilot != null && (copilot.ratePerMinute() == 0 || copilot.dailyQuestions() == 0
                    || copilot.monthlyQuestions() == 0 || copilot.monthlyInputTokens() == 0)) {
                throw new IllegalArgumentException(spec.plan() + " copilot limits must be greater than zero");
            }
            if (spec.plan() != Plan.FREE && (copilot == null || !spec.insights().full())) {
                throw new IllegalArgumentException(spec.plan() + " is paid and needs COPILOT and INSIGHTS_FULL");
            }
        }
        this.plans = Map.copyOf(byPlan);
    }

    public String version() {
        return version;
    }

    public boolean provisional() {
        return provisional;
    }

    public String currency() {
        return currency;
    }

    public PlanSpec spec(Plan plan) {
        return plans.get(plan);
    }

    /** Planos na ordem do enum (Free, Plus, Pro). */
    public List<PlanSpec> specs() {
        return List.of(plans.get(Plan.FREE), plans.get(Plan.PLUS), plans.get(Plan.PRO));
    }

    /** O plano que tem trial opt-in e os dias dele (ADR-0045 §6). */
    public Optional<PlanSpec> trialPlan() {
        return specs().stream().filter(spec -> spec.trialDays() != null).findFirst();
    }

    public Entitlements entitlements(Plan plan, SubscriptionStatus status) {
        PlanSpec spec = plans.get(plan);
        return new Entitlements(plan, status, version, provisional, spec.copilot(), spec.insights(),
                spec.openFinance());
    }
}
