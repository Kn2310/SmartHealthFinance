package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.port.EntitlementReader;
import com.smarthealthfinance.monetization.application.port.MonetizationSettings;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.domain.service.EntitlementResolver;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

/**
 * Implementação da {@link EntitlementReader}: uma leitura indexada da assinatura vigente a cada chamada e a resolução
 * pelas datas (ADR-0046 §2). Com a flag {@code shf.monetization.enforcement} desligada (ADR-0046 §12), quem estaria no
 * Free recebe os entitlements do Plus, iguais às quotas provisórias de antes do M12.
 */
@Service
public class SubscriptionEntitlements implements EntitlementReader {

    private final SubscriptionRepository subscriptions;
    private final PlanCatalog catalog;
    private final Clock clock;
    private final MonetizationSettings settings;

    public SubscriptionEntitlements(SubscriptionRepository subscriptions, PlanCatalog catalog, Clock clock,
                                    MonetizationSettings settings) {
        this.subscriptions = subscriptions;
        this.catalog = catalog;
        this.clock = clock;
        this.settings = settings;
    }

    @Override
    @Transactional(readOnly = true)
    public Entitlements current(WorkspaceId workspaceId) {
        return resolve(subscriptions.findCurrent(workspaceId).orElse(null), clock.instant());
    }

    /** @param subscription a assinatura vigente, ou nulo */
    public Entitlements resolve(Subscription subscription, Instant now) {
        Entitlements resolved = EntitlementResolver.resolve(catalog, subscription, now);
        if (resolved.plan() == Plan.FREE && !settings.enforcement()) {
            return catalog.entitlements(Plan.PLUS, null);
        }
        return resolved;
    }
}
