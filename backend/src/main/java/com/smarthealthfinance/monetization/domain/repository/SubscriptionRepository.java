package com.smarthealthfinance.monetization.domain.repository;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.domain.model.Subscription;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Porta da assinatura. Toda consulta por Workspace; a única varredura global é a do job de expiração. */
public interface SubscriptionRepository {

    /** A assinatura vigente (não EXPIRED); no máximo uma por Workspace. */
    Optional<Subscription> findCurrent(WorkspaceId workspaceId);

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

    /** Varredura do job de expiração (sistema, sem Workspace): vigentes com o prazo vencido em {@code now}. */
    List<Subscription> findDue(Instant now, int limit);
}
