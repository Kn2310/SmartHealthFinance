package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.exception.BillingSyncException;
import com.smarthealthfinance.monetization.application.exception.SubscriptionActiveException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ProviderSubscription;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.exception.InvalidSubscriptionTransitionException;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.model.SubscriptionAuditEntry;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionAuditLog;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.domain.service.ProviderStateMapping;
import com.smarthealthfinance.monetization.domain.service.SubscriptionCauses;
import com.smarthealthfinance.monetization.domain.valueobject.ProviderTerms;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionChange;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionId;
import com.smarthealthfinance.shared.domain.Money;
import com.smarthealthfinance.shared.domain.UuidV7;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.Optional;

/**
 * Aplica o que o provedor diz à assinatura local (ADR-0047 §4.4, §5, §6, §7). Todas as entradas (confirmação do
 * checkout, webhook, troca de plano, cancelamento, reconciliação) passam por aqui, na mesma transação, com a linha
 * travada: o domínio valida a transição e esta classe grava a auditoria e os eventos. Idempotente: o mesmo snapshot duas
 * vezes não muda nada na segunda.
 */
@Service
public class SubscriptionSync {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionSync.class);
    private static final Currency BRL = Currency.getInstance("BRL");

    /** @param changed se este pedido mudou a assinatura (auditou e publicou eventos) */
    public record Applied(Subscription subscription, boolean changed) {
    }

    private final SubscriptionRepository subscriptions;
    private final SubscriptionAuditLog audit;
    private final SubscriptionEvents events;
    private final BillingProvider provider;
    private final PlanCatalog catalog;
    private final Clock clock;
    private final SubscriptionAccess access;

    public SubscriptionSync(SubscriptionRepository subscriptions, SubscriptionAuditLog audit,
                            SubscriptionEvents events, BillingProvider provider, PlanCatalog catalog, Clock clock,
                            SubscriptionAccess access) {
        this.subscriptions = subscriptions;
        this.audit = audit;
        this.events = events;
        this.provider = provider;
        this.catalog = catalog;
        this.clock = clock;
        this.access = access;
    }

    /**
     * Aplica o snapshot à assinatura que tem esta referência do provedor.
     *
     * @param causeOverride  a causa da ação (cancelar, trocar de plano, reconciliar); nula no webhook, que deduz do
     *                       antes e do depois
     * @param providerEventId o evento de origem, para a auditoria; nulo fora do webhook
     * @param actor           quem pediu; nulo no webhook e nos jobs
     * @param expectedWorkspace o Workspace de quem pediu; nulo no webhook e nos jobs
     * @return vazio se não há assinatura local com esta referência
     * @throws BillingSyncException o Workspace do snapshot não é o da assinatura
     */
    @Transactional
    public Optional<Applied> apply(ProviderSubscription snapshot, SubscriptionCause causeOverride,
                                   String providerEventId, UserId actor, WorkspaceId expectedWorkspace) {
        return subscriptions.findByProviderRefForUpdate(snapshot.ref())
                .map(row -> applyLocked(row, snapshot, causeOverride, providerEventId, actor, expectedWorkspace));
    }

    /**
     * Confirma um checkout pago: cria a assinatura do provedor, encerrando o trial opt-in vigente se houver
     * (ADR-0047 §5.2). Se a assinatura já existe (o webhook chegou antes, ou a confirmação repetiu), só aplica o snapshot.
     *
     * @param workspaceId o Workspace da sessão (confirmado pelo chamador)
     * @return vazio se o provedor ainda não tem uma assinatura em curso (checkout não concluído)
     * @throws SubscriptionActiveException o Workspace já tem outra assinatura paga vigente
     * @throws BillingSyncException        o Workspace do snapshot não é o da sessão
     */
    @Transactional
    public Optional<Applied> applyCheckout(WorkspaceId workspaceId, UserId actor, ProviderSubscription snapshot,
                                           String providerEventId) {
        if (snapshot.workspaceId() != null && !snapshot.workspaceId().equals(workspaceId)) {
            throw new BillingSyncException("WORKSPACE_MISMATCH");
        }
        Instant now = clock.instant();
        Optional<SubscriptionStatus> target = ProviderStateMapping.toStatus(snapshot.state(),
                snapshot.cancelAtPeriodEnd());
        if (target.isEmpty() || (target.get() != SubscriptionStatus.TRIALING
                && target.get() != SubscriptionStatus.ACTIVE)) {
            // Checkout incompleto, ou assinatura que já acabou ou foi cancelada no provedor: não nasce assinatura.
            Optional<Subscription> same = subscriptions.findByProviderRefForUpdate(snapshot.ref());
            return same.map(row -> applyLocked(row, snapshot, null, providerEventId, actor, workspaceId));
        }

        Optional<Subscription> existing = subscriptions.findByProviderRefForUpdate(snapshot.ref());
        if (existing.isPresent()) {
            return Optional.of(applyLocked(existing.get(), snapshot, null, providerEventId, actor, workspaceId));
        }

        Subscription current = subscriptions.findCurrentForUpdate(workspaceId).orElse(null);
        if (current != null && current.providerSubscriptionId().filter(snapshot.ref()::equals).isPresent()) {
            // Corrida: outro pedido criou esta mesma assinatura entre a leitura acima e esta. É a mesma, não conflito.
            return Optional.of(applyLocked(current, snapshot, null, providerEventId, actor, workspaceId));
        }
        Plan effectiveBefore = SubscriptionViews.effectivePlan(current, now);
        if (current != null) {
            closeForReplacement(current, actor, providerEventId, now);
        }

        Subscription created = Subscription.startFromProvider(SubscriptionId.generate(now), workspaceId,
                creator(actor, workspaceId), provider.code(), snapshot.ref(),
                snapshot.customerRef(), termsOf(snapshot, target.get()), catalog.version(), now);
        if (!subscriptions.addIfAbsent(created)) {
            // Corrida: outro pedido criou a assinatura (ou uma vigente apareceu) entre a leitura e a inserção.
            Optional<Subscription> winner = subscriptions.findByProviderRefForUpdate(snapshot.ref());
            if (winner.isPresent()) {
                return Optional.of(applyLocked(winner.get(), snapshot, null, providerEventId, actor, workspaceId));
            }
            throw new SubscriptionActiveException();
        }
        audit.append(new SubscriptionAuditEntry(UuidV7.generate(now), created, null,
                SubscriptionCause.CHECKOUT_COMPLETED, actor, now, providerEventId));
        events.subscriptionChanged(created, null, SubscriptionCause.CHECKOUT_COMPLETED);
        Plan effectiveAfter = SubscriptionViews.effectivePlan(created, now);
        if (effectiveAfter != effectiveBefore) {
            events.entitlementsChanged(created, effectiveAfter, now);
        }
        log.info("Checkout confirmed subscriptionId={} workspaceId={} plan={} status={}", created.id(), workspaceId,
                created.plan(), created.status());
        return Optional.of(new Applied(created, true));
    }

    private Applied applyLocked(Subscription row, ProviderSubscription snapshot, SubscriptionCause causeOverride,
                                String providerEventId, UserId actor, WorkspaceId expectedWorkspace) {
        if ((snapshot.workspaceId() != null && !snapshot.workspaceId().equals(row.workspaceId()))
                || (expectedWorkspace != null && !expectedWorkspace.equals(row.workspaceId()))
                || customerDiffers(row, snapshot)) {
            // O provedor diz que o objeto é de outro Workspace (ou de outro cliente): nada é aplicado, em nenhum dos dois.
            throw new BillingSyncException("WORKSPACE_MISMATCH");
        }
        Optional<SubscriptionStatus> target = ProviderStateMapping.toStatus(snapshot.state(),
                snapshot.cancelAtPeriodEnd());
        if (target.isEmpty()) {
            return new Applied(row, false);
        }
        // Um salto que o ciclo de vida não tem (TRIALING para PAST_DUE, PAST_DUE para CANCELED) vira duas transições
        // por ACTIVE, cada uma com a sua auditoria e o seu evento, com o mesmo evento de origem.
        Subscription current = row;
        boolean changed = false;
        for (SubscriptionStatus step : row.stepsTo(target.get())) {
            applyStep(current, termsOf(snapshot, step), null, providerEventId, actor);
            changed = true;
            current = subscriptions.findByProviderRefForUpdate(snapshot.ref()).orElseThrow();
        }
        Applied last = applyStep(current, termsOf(snapshot, target.get()), causeOverride, providerEventId, actor);
        return new Applied(last.subscription(), changed || last.changed());
    }

    /** O cliente do provedor da assinatura é sempre conferido: assinatura e snapshot não podem ser de clientes diferentes. */
    private static boolean customerDiffers(Subscription row, ProviderSubscription snapshot) {
        return snapshot.customerRef() != null && row.providerCustomerId().isPresent()
                && !row.providerCustomerId().get().equals(snapshot.customerRef());
    }

    private Applied applyStep(Subscription row, ProviderTerms terms, SubscriptionCause causeOverride,
                              String providerEventId, UserId actor) {
        Instant now = clock.instant();
        Plan effectiveBefore = SubscriptionViews.effectivePlan(row, now);
        SubscriptionChange change;
        try {
            change = row.syncWithProvider(terms, now);
        } catch (InvalidSubscriptionTransitionException e) {
            // O provedor mandou uma transição que o ciclo de vida não tem (ex.: voltar a TRIALING): repetir não resolve.
            throw new BillingSyncException("INVALID_TRANSITION");
        } catch (IllegalArgumentException e) {
            // Período ou plano que o domínio recusa: o snapshot é que está errado, e repetir dá o mesmo.
            throw new BillingSyncException("INVALID_SNAPSHOT");
        }
        if (!change.changed()) {
            return new Applied(row, false);
        }
        subscriptions.save(row);
        SubscriptionCause cause = causeOverride != null ? causeOverride
                : SubscriptionCauses.forProviderChange(change, row);
        audit.append(new SubscriptionAuditEntry(UuidV7.generate(now), row, change.previousStatus(), cause, actor, now,
                providerEventId));
        events.subscriptionChanged(row, change.previousStatus(), cause);
        Plan effectiveAfter = SubscriptionViews.effectivePlan(row, now);
        if (effectiveAfter != effectiveBefore) {
            events.entitlementsChanged(row, effectiveAfter, now);
        }
        log.info("Subscription synced subscriptionId={} workspaceId={} from={} to={} cause={}", row.id(),
                row.workspaceId(), change.previousStatus(), row.status(), cause);
        return new Applied(row, true);
    }

    /**
     * Expira a assinatura vigente se ela é {@code id} e o prazo continua vencido, na própria transação e com a linha
     * travada (o job de expiração, ADR-0046 §7). Idempotente.
     *
     * @return true se expirou agora
     */
    @Transactional
    public boolean expireIfDue(WorkspaceId workspaceId, SubscriptionId id) {
        Instant now = clock.instant();
        Subscription row = subscriptions.findCurrentForUpdate(workspaceId).filter(found -> found.id().equals(id))
                .orElse(null);
        if (row == null || !row.isPastDeadline(now)) {
            return false;
        }
        SubscriptionStatus previous = row.status();
        SubscriptionCause cause = previous == SubscriptionStatus.PAST_DUE ? SubscriptionCause.GRACE_ENDED
                : SubscriptionCause.PERIOD_ENDED;
        if (!row.expire(now)) {
            return false;
        }
        subscriptions.save(row);
        audit.append(new SubscriptionAuditEntry(UuidV7.generate(now), row, previous, cause, null, now));
        events.subscriptionChanged(row, previous, cause);
        events.entitlementsChanged(row, Plan.FREE, now);
        return true;
    }

    /**
     * Libera a vaga do índice único da assinatura vigente antes de a do provedor nascer: o trial em curso termina como
     * convertido; uma linha vencida que o job ainda não expirou expira agora; qualquer outra assinatura que concede
     * acesso é conflito.
     */
    private void closeForReplacement(Subscription current, UserId actor, String providerEventId, Instant now) {
        SubscriptionStatus previous = current.status();
        SubscriptionCause cause;
        if (current.origin() == SubscriptionOrigin.TRIAL && current.grantsAccess(now)) {
            current.convertTrial(now);
            cause = SubscriptionCause.TRIAL_CONVERTED;
        } else if (!current.grantsAccess(now)) {
            current.expire(now);
            cause = previous == SubscriptionStatus.PAST_DUE ? SubscriptionCause.GRACE_ENDED
                    : SubscriptionCause.PERIOD_ENDED;
        } else {
            throw new SubscriptionActiveException();
        }
        subscriptions.save(current);
        audit.append(new SubscriptionAuditEntry(UuidV7.generate(now), current, previous, cause, actor, now,
                providerEventId));
        events.subscriptionChanged(current, previous, cause);
    }

    /**
     * Quem pediu a assinatura: a pessoa autenticada na confirmação; no webhook, o dono do Workspace (nada de pessoa
     * vai ao provedor).
     */
    private UserId creator(UserId actor, WorkspaceId workspaceId) {
        return actor != null ? actor : access.ownerOf(workspaceId);
    }

    private ProviderTerms termsOf(ProviderSubscription snapshot, SubscriptionStatus target) {
        Money price = snapshot.price() != null ? snapshot.price() : catalogPrice(snapshot.plan());
        return new ProviderTerms(target, snapshot.plan(), snapshot.periodStart(), snapshot.periodEnd(),
                snapshot.cancelAtPeriodEnd(), snapshot.scheduledPlan(), price);
    }

    private Money catalogPrice(Plan plan) {
        return new Money(catalog.spec(plan).price(), BRL);
    }
}
