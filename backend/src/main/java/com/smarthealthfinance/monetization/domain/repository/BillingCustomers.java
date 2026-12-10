package com.smarthealthfinance.monetization.domain.repository;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;

import java.time.Instant;
import java.util.Optional;

/** O cliente do provedor de cada Workspace, um só, criado no primeiro checkout (ADR-0047 §4.1). */
public interface BillingCustomers {

    /** O cliente do Workspace neste provedor; vazio se ainda não foi criado ou é de outro provedor. */
    Optional<String> find(WorkspaceId workspaceId, BillingProviderCode provider);

    /**
     * Guarda o cliente se o Workspace ainda não tem um deste provedor; dois checkouts simultâneos não duplicam. Trocar
     * de provedor (só em ambiente de desenvolvimento) substitui o cliente do outro.
     *
     * @return o cliente que ficou valendo
     */
    String addIfAbsent(WorkspaceId workspaceId, BillingProviderCode provider, String customerRef, Instant now);
}
