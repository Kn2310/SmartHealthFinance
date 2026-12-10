package com.smarthealthfinance.monetization.infrastructure.persistence.adapter;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.infrastructure.persistence.entity.SubscriptionJpaEntity;
import com.smarthealthfinance.monetization.infrastructure.persistence.repository.SubscriptionJpaRepository;
import com.smarthealthfinance.shared.domain.Money;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JpaSubscriptionRepository implements SubscriptionRepository {

    private final SubscriptionJpaRepository jpa;

    public JpaSubscriptionRepository(SubscriptionJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Optional<Subscription> findCurrent(WorkspaceId workspaceId) {
        return jpa.findFirstByWorkspaceIdAndStatusNot(workspaceId.value(), SubscriptionStatus.EXPIRED)
                .map(SubscriptionJpaEntity::toDomain);
    }

    @Override
    public Optional<Subscription> findCurrentForUpdate(WorkspaceId workspaceId) {
        return jpa.lockCurrent(workspaceId.value(), SubscriptionStatus.EXPIRED).map(SubscriptionJpaEntity::toDomain);
    }

    @Override
    public Optional<Subscription> findByProviderRefForUpdate(String providerSubscriptionId) {
        return jpa.lockByProviderRef(providerSubscriptionId).map(SubscriptionJpaEntity::toDomain);
    }

    @Override
    public List<Subscription> findReconcilable(BillingProviderCode provider, UUID afterId, int limit) {
        return jpa.findReconcilable(provider, SubscriptionStatus.EXPIRED, afterId == null ? new UUID(0, 0) : afterId,
                        PageRequest.ofSize(limit)).stream()
                .map(SubscriptionJpaEntity::toDomain)
                .toList();
    }

    @Override
    public boolean trialUsed(WorkspaceId workspaceId) {
        return jpa.existsByWorkspaceIdAndOrigin(workspaceId.value(), SubscriptionOrigin.TRIAL);
    }

    /** Só linhas recém-criadas: sem carência, downgrade agendado, cancelamento nem fim. */
    @Override
    public boolean addIfAbsent(Subscription subscription) {
        if (subscription.version() != 0 || subscription.graceEndsAt().isPresent()
                || subscription.pendingPlan().isPresent() || subscription.endedAt().isPresent()
                || subscription.cancelAtPeriodEnd()) {
            throw new IllegalArgumentException("only a newly created subscription can be added");
        }
        return jpa.insertIfAbsent(subscription.id().value(), subscription.workspaceId().value(),
                subscription.plan().name(), subscription.status().name(), subscription.origin().name(),
                subscription.catalogVersion(), subscription.price().map(Money::amount).orElse(null),
                subscription.currentPeriodStart(), subscription.currentPeriodEnd(), subscription.createdBy().value(),
                subscription.createdAt(), subscription.updatedAt(),
                subscription.provider().map(BillingProviderCode::name).orElse(null),
                subscription.providerSubscriptionId().orElse(null),
                subscription.providerCustomerId().orElse(null)) == 1;
    }

    @Override
    public void save(Subscription subscription) {
        // Com flush: a linha do trial precisa estar EXPIRED no banco antes de a do provedor nascer (índice único da
        // assinatura vigente), e uma falha de lock otimista aparece aqui, não no commit.
        jpa.saveAndFlush(SubscriptionJpaEntity.from(subscription));
    }

    @Override
    public List<Subscription> findDue(Instant now, int limit) {
        return jpa.findDue(List.of(SubscriptionStatus.TRIALING, SubscriptionStatus.CANCELED),
                        SubscriptionStatus.PAST_DUE, now, PageRequest.ofSize(limit)).stream()
                .map(SubscriptionJpaEntity::toDomain)
                .toList();
    }
}
