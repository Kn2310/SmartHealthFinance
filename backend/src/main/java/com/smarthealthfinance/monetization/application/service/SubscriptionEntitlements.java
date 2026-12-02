package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.exception.CatalogVersionMismatchException;
import com.smarthealthfinance.monetization.application.port.EntitlementReader;
import com.smarthealthfinance.monetization.application.port.MonetizationSettings;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.domain.service.EntitlementResolver;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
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

    private static final Logger log = LoggerFactory.getLogger(SubscriptionEntitlements.class);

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

    /**
     * Transação própria (REQUIRES_NEW): quem chama costuma estar numa transação de caso de uso (Insights), e uma falha
     * aqui, inclusive um erro SQL que aborta a transação do Postgres, não pode marcá-la como rollback-only nem
     * invalidá-la. A falha sobe como exceção e o consumidor decide (Copilot: 503; Insights: regra do Free).
     *
     * @throws CatalogVersionMismatchException a assinatura foi gravada com outra versão de catálogo (ADR-0046 §3)
     */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Entitlements current(WorkspaceId workspaceId) {
        Subscription subscription = subscriptions.findCurrent(workspaceId).orElse(null);
        if (subscription != null && !subscription.catalogVersion().equals(catalog.version())) {
            log.warn("Subscription catalog version mismatch workspaceId={} stored={} loaded={}", workspaceId,
                    subscription.catalogVersion(), catalog.version());
            throw new CatalogVersionMismatchException(subscription.catalogVersion(), catalog.version());
        }
        return resolve(subscription, clock.instant());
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
