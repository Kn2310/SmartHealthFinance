package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import org.springframework.stereotype.Service;

/** O catálogo de planos vigente (ADR-0046 §5). Só exige autenticação: o catálogo não é dado de Workspace. */
@Service
public class GetPlans {

    private final PlanCatalog catalog;

    public GetPlans(PlanCatalog catalog) {
        this.catalog = catalog;
    }

    public PlanCatalog execute() {
        return catalog;
    }
}
