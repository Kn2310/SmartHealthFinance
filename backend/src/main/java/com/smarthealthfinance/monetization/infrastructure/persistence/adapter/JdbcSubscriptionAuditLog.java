package com.smarthealthfinance.monetization.infrastructure.persistence.adapter;

import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.model.SubscriptionAuditEntry;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionAuditLog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;

/** Só insere; a tabela recusa UPDATE por trigger (ADR-0046 §4). */
@Repository
public class JdbcSubscriptionAuditLog implements SubscriptionAuditLog {

    private final JdbcTemplate jdbc;

    public JdbcSubscriptionAuditLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(SubscriptionAuditEntry entry) {
        Subscription subscription = entry.subscription();
        SubscriptionStatus from = entry.fromStatus();
        UserId actor = entry.actor();
        jdbc.update("""
                insert into subscription_audit (id, subscription_id, workspace_id, from_status, to_status, plan, cause,
                                                actor_user_id, occurred_at, provider_event_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, entry.id(), subscription.id().value(), subscription.workspaceId().value(),
                from == null ? null : from.name(), subscription.status().name(), subscription.plan().name(),
                entry.cause().name(), actor == null ? null : actor.value(), Timestamp.from(entry.occurredAt()),
                entry.providerEventId());
    }
}
