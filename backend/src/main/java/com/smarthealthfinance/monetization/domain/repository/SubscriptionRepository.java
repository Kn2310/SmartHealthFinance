package com.smarthealthfinance.monetization.domain.repository;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.model.Subscription;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Porta da assinatura. Toda consulta por Workspace; a única varredura global é a do job de expiração. */
public interface SubscriptionRepository {

    /** A assinatura vigente (não EXPIRED); no máximo uma por Workspace. */
    Optional<Subscription> findCurrent(WorkspaceId workspaceId);

    /**
     * A assinatura vigente com lock de escrita até o fim da transação: as ações do usuário, a confirmação do checkout, os
     * webhooks e a reconciliação não se atropelam (ADR-0047 §6, §7).
     */
    Optional<Subscription> findCurrentForUpdate(WorkspaceId workspaceId);

    /**
     * A assinatura que corresponde à do provedor (qualquer estado), com lock de escrita. Consulta de sistema, sem
     * Workspace: o webhook só conhece a referência do provedor. Quem usa confere o Workspace do snapshot.
     */
    Optional<Subscription> findByProviderRefForUpdate(String providerSubscriptionId);

    /** Alguma assinatura de origem TRIAL, vigente ou não: o trial é um por Workspace. */
    boolean trialUsed(WorkspaceId workspaceId);

    /**
     * Insere sem lançar se o banco recusar por unicidade (já há assinatura vigente ou trial usado): é a garantia contra
     * dois pedidos simultâneos.
     *
     * @return false se não inseriu
     */
    boolean addIfAbsent(Subscription subscription);

    /** Atualiza com lock otimista. */
    void save(Subscription subscription);

    /**
     * Varredura da reconciliação (sistema, sem Workspace): as do provedor ainda não expiradas, em ordem de id, depois de
     * {@code afterId} (nulo no começo).
     */
    List<Subscription> findReconcilable(BillingProviderCode provider, UUID afterId, int limit);

    /** Varredura do job de expiração (sistema, sem Workspace): vigentes com o prazo vencido em {@code now}. */
    List<Subscription> findDue(Instant now, int limit);
}
