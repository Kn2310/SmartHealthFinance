package com.smarthealthfinance.monetization.infrastructure.persistence.repository;

import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.infrastructure.persistence.entity.SubscriptionJpaEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SubscriptionJpaRepository extends JpaRepository<SubscriptionJpaEntity, UUID> {

    Optional<SubscriptionJpaEntity> findFirstByWorkspaceIdAndStatusNot(UUID workspaceId, SubscriptionStatus status);

    boolean existsByWorkspaceIdAndOrigin(UUID workspaceId, SubscriptionOrigin origin);

    /** Varredura de sistema do job de expiração: sem Workspace, só o que tem prazo vencido. */
    @Query("""
            select s from SubscriptionJpaEntity s
            where (s.status in :periodStatuses and s.currentPeriodEnd <= :now)
               or (s.status = :pastDue and s.graceEndsAt <= :now)
            order by s.updatedAt, s.id
            """)
    List<SubscriptionJpaEntity> findDue(@Param("periodStatuses") Collection<SubscriptionStatus> periodStatuses,
                                        @Param("pastDue") SubscriptionStatus pastDue, @Param("now") Instant now,
                                        Pageable pageable);

    /** Os índices únicos parciais decidem a corrida: conflito não lança, devolve 0. */
    @Modifying
    @Query(value = """
            insert into subscriptions (id, workspace_id, plan, status, origin, catalog_version, price_amount,
                                       price_currency, current_period_start, current_period_end, grace_ends_at,
                                       cancel_at_period_end, pending_plan, ended_at, created_by, created_at,
                                       updated_at, version)
            values (:id, :workspaceId, :plan, :status, :origin, :catalogVersion, cast(:price as numeric), 'BRL', :periodStart,
                    :periodEnd, null, false, null, null, :createdBy, :createdAt, :updatedAt, 0)
            on conflict do nothing
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id, @Param("workspaceId") UUID workspaceId, @Param("plan") String plan,
                       @Param("status") String status, @Param("origin") String origin,
                       @Param("catalogVersion") String catalogVersion, @Param("price") BigDecimal price,
                       @Param("periodStart") Instant periodStart, @Param("periodEnd") Instant periodEnd,
                       @Param("createdBy") UUID createdBy, @Param("createdAt") Instant createdAt,
                       @Param("updatedAt") Instant updatedAt);
}
