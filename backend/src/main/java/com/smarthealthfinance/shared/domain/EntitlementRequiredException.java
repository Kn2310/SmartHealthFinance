package com.smarthealthfinance.shared.domain;

/**
 * O plano do Workspace não inclui o recurso (ADR-0045 §10): 403 {@code ENTITLEMENT_REQUIRED}. Compartilhada porque
 * quem barra é o Copilot (admissão) e os Insights (insight oculto), e quem responde é o handler do módulo de
 * monetização. Só códigos, nunca dado da pessoa.
 *
 * @param entitlement a chave do catálogo ({@code COPILOT}, {@code INSIGHTS_FULL})
 * @param requiredPlan o menor plano que a concede ({@code PLUS})
 */
public final class EntitlementRequiredException extends RuntimeException {

    private final String entitlement;
    private final String requiredPlan;

    public EntitlementRequiredException(String entitlement, String requiredPlan) {
        super("EntitlementRequiredException " + entitlement);
        this.entitlement = entitlement;
        this.requiredPlan = requiredPlan;
    }

    public String entitlement() {
        return entitlement;
    }

    public String requiredPlan() {
        return requiredPlan;
    }
}
