package com.smarthealthfinance.monetization.infrastructure.persistence.entity;

import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionId;
import com.smarthealthfinance.shared.domain.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

/**
 * A coluna {@code price_currency} (sempre BRL, com check no banco) não é mapeada: o domínio guarda o preço em reais e o
 * valor padrão da coluna cobre a inserção.
 */
@Entity
@Table(name = "subscriptions")
public class SubscriptionJpaEntity {

    private static final Currency BRL = Currency.getInstance("BRL");

    @Id
    private UUID id;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Plan plan;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SubscriptionStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private SubscriptionOrigin origin;

    @Column(name = "catalog_version", nullable = false, updatable = false)
    private String catalogVersion;

    @Column(name = "price_amount", precision = 19, scale = 4)
    private BigDecimal priceAmount;

    @Column(name = "current_period_start", nullable = false)
    private Instant currentPeriodStart;

    @Column(name = "current_period_end", nullable = false)
    private Instant currentPeriodEnd;

    @Column(name = "grace_ends_at")
    private Instant graceEndsAt;

    @Column(name = "cancel_at_period_end", nullable = false)
    private boolean cancelAtPeriodEnd;

    @Enumerated(EnumType.STRING)
    @Column(name = "pending_plan")
    private Plan pendingPlan;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    /** Só a origem PROVIDER tem provedor e referências (ADR-0047 §8); imutáveis depois de gravadas. */
    @Enumerated(EnumType.STRING)
    @Column(updatable = false)
    private BillingProviderCode provider;

    @Column(name = "provider_subscription_id", updatable = false)
    private String providerSubscriptionId;

    @Column(name = "provider_customer_id", updatable = false)
    private String providerCustomerId;

    protected SubscriptionJpaEntity() {
    }

    public static SubscriptionJpaEntity from(Subscription subscription) {
        SubscriptionJpaEntity entity = new SubscriptionJpaEntity();
        entity.id = subscription.id().value();
        entity.workspaceId = subscription.workspaceId().value();
        entity.plan = subscription.plan();
        entity.status = subscription.status();
        entity.origin = subscription.origin();
        entity.catalogVersion = subscription.catalogVersion();
        entity.priceAmount = subscription.price().map(Money::amount).orElse(null);
        entity.currentPeriodStart = subscription.currentPeriodStart();
        entity.currentPeriodEnd = subscription.currentPeriodEnd();
        entity.graceEndsAt = subscription.graceEndsAt().orElse(null);
        entity.cancelAtPeriodEnd = subscription.cancelAtPeriodEnd();
        entity.pendingPlan = subscription.pendingPlan().orElse(null);
        entity.endedAt = subscription.endedAt().orElse(null);
        entity.createdBy = subscription.createdBy().value();
        entity.createdAt = subscription.createdAt();
        entity.updatedAt = subscription.updatedAt();
        entity.version = subscription.version();
        entity.provider = subscription.provider().orElse(null);
        entity.providerSubscriptionId = subscription.providerSubscriptionId().orElse(null);
        entity.providerCustomerId = subscription.providerCustomerId().orElse(null);
        return entity;
    }

    public Subscription toDomain() {
        return Subscription.restore(new SubscriptionId(id), new WorkspaceId(workspaceId), plan, status, origin,
                catalogVersion, priceAmount == null ? null : new Money(priceAmount, BRL), currentPeriodStart,
                currentPeriodEnd, graceEndsAt, cancelAtPeriodEnd, pendingPlan, endedAt, new UserId(createdBy),
                createdAt, updatedAt, version, provider, providerSubscriptionId, providerCustomerId);
    }
}
