package com.smarthealthfinance.monetization.domain.model;

import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Linha da trilha de auditoria, só de inserção (ADR-0046 §4). {@code fromStatus} nulo na criação; {@code actor} nulo
 * quando quem agiu foi o job. O plano e o estado de chegada são os da {@code subscription} depois da transição.
 */
public record SubscriptionAuditEntry(UUID id, Subscription subscription, SubscriptionStatus fromStatus,
                                     SubscriptionCause cause, UserId actor, Instant occurredAt) {

    public SubscriptionAuditEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(subscription, "subscription");
        Objects.requireNonNull(cause, "cause");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
