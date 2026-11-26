package com.smarthealthfinance.monetization.domain.repository;

import com.smarthealthfinance.monetization.domain.model.SubscriptionAuditEntry;

/** Trilha só de inserção, gravada na mesma transação da mudança (ADR-0046 §4). */
public interface SubscriptionAuditLog {

    void append(SubscriptionAuditEntry entry);
}
