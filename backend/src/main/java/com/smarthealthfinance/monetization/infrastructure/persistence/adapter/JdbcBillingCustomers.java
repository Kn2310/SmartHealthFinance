package com.smarthealthfinance.monetization.infrastructure.persistence.adapter;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.repository.BillingCustomers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

/** Um cliente do provedor por Workspace (ADR-0047 §4.1). Só o id opaco; nada do pagador além do que o provedor guarda. */
@Repository
public class JdbcBillingCustomers implements BillingCustomers {

    private final JdbcTemplate jdbc;

    public JdbcBillingCustomers(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<String> find(WorkspaceId workspaceId, BillingProviderCode provider) {
        return jdbc.queryForList("select customer_id from billing_customers where workspace_id = ? and provider = ?",
                String.class, workspaceId.value(), provider.name()).stream().findFirst();
    }

    @Override
    public String addIfAbsent(WorkspaceId workspaceId, BillingProviderCode provider, String customerRef,
                              Instant now) {
        // Mesmo provedor: quem chegou primeiro vale. Outro provedor (troca de ambiente de desenvolvimento): substitui.
        jdbc.update("""
                insert into billing_customers (workspace_id, provider, customer_id, created_at)
                values (?, ?, ?, ?)
                on conflict (workspace_id) do update
                  set provider = excluded.provider, customer_id = excluded.customer_id,
                      created_at = excluded.created_at
                  where billing_customers.provider <> excluded.provider
                """, workspaceId.value(), provider.name(), customerRef, Timestamp.from(now));
        return find(workspaceId, provider).orElseThrow();
    }
}
