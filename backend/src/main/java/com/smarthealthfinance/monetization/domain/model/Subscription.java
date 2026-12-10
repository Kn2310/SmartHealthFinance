package com.smarthealthfinance.monetization.domain.model;

import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.exception.InvalidSubscriptionTransitionException;
import com.smarthealthfinance.monetization.domain.valueobject.ProviderTerms;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionChange;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionId;
import com.smarthealthfinance.shared.domain.Money;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Assinatura de um Workspace (ADR-0045 §1, §5; ADR-0046 §1). O Free não tem linha. As transições seguem o ciclo de vida
 * aprovado e lançam {@link InvalidSubscriptionTransitionException} fora dele; repetir a transição para o estado em que
 * já está devolve {@code false} (idempotente). O tempo vem de fora: o domínio não chama o relógio.
 */
public class Subscription {

    /** Carência de um pagamento que falhou: a primeira falha mais 7 dias (ADR-0045 §5, ADR-0047 §4). */
    public static final Duration GRACE_PERIOD = Duration.ofDays(7);

    private final SubscriptionId id;
    private final WorkspaceId workspaceId;
    private Plan plan;
    private SubscriptionStatus status;
    private final SubscriptionOrigin origin;
    private final String catalogVersion;
    private Money price;
    private Instant currentPeriodStart;
    private Instant currentPeriodEnd;
    private Instant graceEndsAt;
    private boolean cancelAtPeriodEnd;
    private Plan pendingPlan;
    private Instant endedAt;
    private final UserId createdBy;
    private final Instant createdAt;
    private Instant updatedAt;
    private final long version;
    private final BillingProviderCode provider;
    private final String providerSubscriptionId;
    private final String providerCustomerId;

    private Subscription(SubscriptionId id, WorkspaceId workspaceId, Plan plan, SubscriptionStatus status,
                         SubscriptionOrigin origin, String catalogVersion, Money price, Instant currentPeriodStart,
                         Instant currentPeriodEnd, Instant graceEndsAt, boolean cancelAtPeriodEnd, Plan pendingPlan,
                         Instant endedAt, UserId createdBy, Instant createdAt, Instant updatedAt, long version,
                         BillingProviderCode provider, String providerSubscriptionId, String providerCustomerId) {
        this.id = Objects.requireNonNull(id, "id");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.plan = Objects.requireNonNull(plan, "plan");
        this.status = Objects.requireNonNull(status, "status");
        this.origin = Objects.requireNonNull(origin, "origin");
        this.catalogVersion = Objects.requireNonNull(catalogVersion, "catalogVersion");
        this.price = price;
        this.currentPeriodStart = Objects.requireNonNull(currentPeriodStart, "currentPeriodStart");
        this.currentPeriodEnd = Objects.requireNonNull(currentPeriodEnd, "currentPeriodEnd");
        this.graceEndsAt = graceEndsAt;
        this.cancelAtPeriodEnd = cancelAtPeriodEnd;
        this.pendingPlan = pendingPlan;
        this.endedAt = endedAt;
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        this.version = version;
        this.provider = provider;
        this.providerSubscriptionId = providerSubscriptionId;
        this.providerCustomerId = providerCustomerId;
        if ((provider == null) != (providerSubscriptionId == null)) {
            throw new IllegalArgumentException("provider and providerSubscriptionId go together");
        }
        if (plan == Plan.FREE) {
            throw new IllegalArgumentException("FREE has no subscription");
        }
        if (!currentPeriodEnd.isAfter(currentPeriodStart)) {
            throw new IllegalArgumentException("period must end after it starts");
        }
        if ((status == SubscriptionStatus.PAST_DUE) != (graceEndsAt != null)) {
            throw new IllegalArgumentException("only a PAST_DUE subscription has graceEndsAt");
        }
        if ((status == SubscriptionStatus.EXPIRED) != (endedAt != null)) {
            throw new IllegalArgumentException("only an EXPIRED subscription has endedAt");
        }
        if (pendingPlan != null && (plan != Plan.PRO || pendingPlan != Plan.PLUS)) {
            throw new IllegalArgumentException("only a PRO subscription can schedule a downgrade to PLUS");
        }
    }

    /** Trial opt-in: {@code plan} por {@code trialDays}, sem preço e sem provedor (ADR-0045 §6). */
    public static Subscription startTrial(SubscriptionId id, WorkspaceId workspaceId, UserId createdBy, Plan plan,
                                          String catalogVersion, int trialDays, Instant now) {
        if (trialDays <= 0) {
            throw new IllegalArgumentException("trialDays must be positive");
        }
        return new Subscription(id, workspaceId, plan, SubscriptionStatus.TRIALING, SubscriptionOrigin.TRIAL,
                catalogVersion, null, now, now.plus(Duration.ofDays(trialDays)), null, false, null, null, createdBy,
                now, now, 0, null, null, null);
    }

    /**
     * Assinatura nascida do checkout do provedor (ADR-0047 §5.1, §5.2): {@code TRIALING} (primeira cobrança no fim do
     * trial) ou {@code ACTIVE} (cobrada na hora), com o plano, o ciclo e o preço que o provedor contratou. Cancelamento
     * e downgrade chegam depois, pelo webhook ou pela reconciliação.
     */
    public static Subscription startFromProvider(SubscriptionId id, WorkspaceId workspaceId, UserId createdBy,
                                                 BillingProviderCode provider, String providerSubscriptionId,
                                                 String providerCustomerId, ProviderTerms terms,
                                                 String catalogVersion, Instant now) {
        if (terms.status() != SubscriptionStatus.TRIALING && terms.status() != SubscriptionStatus.ACTIVE) {
            throw new IllegalArgumentException("a provider subscription starts TRIALING or ACTIVE");
        }
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(providerSubscriptionId, "providerSubscriptionId");
        return new Subscription(id, workspaceId, terms.plan(), terms.status(), SubscriptionOrigin.PROVIDER,
                catalogVersion, terms.price(), terms.periodStart(), terms.periodEnd(), null, false, null, null,
                createdBy, now, now, 0, provider, providerSubscriptionId, providerCustomerId);
    }

    public static Subscription restore(SubscriptionId id, WorkspaceId workspaceId, Plan plan,
                                       SubscriptionStatus status, SubscriptionOrigin origin, String catalogVersion,
                                       Money price, Instant currentPeriodStart, Instant currentPeriodEnd,
                                       Instant graceEndsAt, boolean cancelAtPeriodEnd, Plan pendingPlan,
                                       Instant endedAt, UserId createdBy, Instant createdAt, Instant updatedAt,
                                       long version) {
        return restore(id, workspaceId, plan, status, origin, catalogVersion, price, currentPeriodStart,
                currentPeriodEnd, graceEndsAt, cancelAtPeriodEnd, pendingPlan, endedAt, createdBy, createdAt,
                updatedAt, version, null, null, null);
    }

    public static Subscription restore(SubscriptionId id, WorkspaceId workspaceId, Plan plan,
                                       SubscriptionStatus status, SubscriptionOrigin origin, String catalogVersion,
                                       Money price, Instant currentPeriodStart, Instant currentPeriodEnd,
                                       Instant graceEndsAt, boolean cancelAtPeriodEnd, Plan pendingPlan,
                                       Instant endedAt, UserId createdBy, Instant createdAt, Instant updatedAt,
                                       long version, BillingProviderCode provider, String providerSubscriptionId,
                                       String providerCustomerId) {
        return new Subscription(id, workspaceId, plan, status, origin, catalogVersion, price, currentPeriodStart,
                currentPeriodEnd, graceEndsAt, cancelAtPeriodEnd, pendingPlan, endedAt, createdBy, createdAt,
                updatedAt, version, provider, providerSubscriptionId, providerCustomerId);
    }

    /**
     * Assinou (TRIALING ou PAST_DUE para ACTIVE), com o ciclo e o preço contratados.
     *
     * @return false se já estava ACTIVE
     */
    public boolean activate(Instant periodStart, Instant periodEnd, Money contractedPrice, Instant now) {
        if (status == SubscriptionStatus.ACTIVE) {
            return false;
        }
        if (status != SubscriptionStatus.TRIALING && status != SubscriptionStatus.PAST_DUE) {
            throw new InvalidSubscriptionTransitionException(status, "activate");
        }
        if (!periodEnd.isAfter(periodStart)) {
            throw new IllegalArgumentException("period must end after it starts");
        }
        Objects.requireNonNull(contractedPrice, "price");
        status = SubscriptionStatus.ACTIVE;
        price = contractedPrice;
        currentPeriodStart = periodStart;
        currentPeriodEnd = periodEnd;
        graceEndsAt = null;
        touch(now);
        return true;
    }

    /** Cobrança falhou: ACTIVE para PAST_DUE, com carência até {@code graceEnd}. @return false se já estava */
    public boolean markPastDue(Instant graceEnd, Instant now) {
        if (status == SubscriptionStatus.PAST_DUE) {
            return false;
        }
        if (status != SubscriptionStatus.ACTIVE) {
            throw new InvalidSubscriptionTransitionException(status, "markPastDue");
        }
        if (!graceEnd.isAfter(now)) {
            throw new IllegalArgumentException("grace must end in the future");
        }
        status = SubscriptionStatus.PAST_DUE;
        graceEndsAt = graceEnd;
        touch(now);
        return true;
    }

    /**
     * Cancelou: ACTIVE para CANCELED, com direito até o fim do ciclo. PAST_DUE não vai a CANCELED (só paga ou expira).
     *
     * @return false se já estava CANCELED
     */
    public boolean cancel(Instant now) {
        if (status == SubscriptionStatus.CANCELED) {
            return false;
        }
        if (status != SubscriptionStatus.ACTIVE) {
            throw new InvalidSubscriptionTransitionException(status, "cancel");
        }
        status = SubscriptionStatus.CANCELED;
        cancelAtPeriodEnd = true;
        pendingPlan = null;
        touch(now);
        return true;
    }

    /** Reativou antes do fim do ciclo: CANCELED para ACTIVE. @return false se já estava ACTIVE */
    public boolean reactivate(Instant now) {
        if (status == SubscriptionStatus.ACTIVE) {
            return false;
        }
        if (status != SubscriptionStatus.CANCELED || !now.isBefore(currentPeriodEnd)) {
            throw new InvalidSubscriptionTransitionException(status, "reactivate");
        }
        status = SubscriptionStatus.ACTIVE;
        cancelAtPeriodEnd = false;
        touch(now);
        return true;
    }

    /** Pagou (PAST_DUE para ACTIVE) com o ciclo seguinte; num ACTIVE, renova o ciclo e aplica o downgrade agendado. */
    public void renew(Instant periodStart, Instant periodEnd, Instant now) {
        if (status != SubscriptionStatus.ACTIVE && status != SubscriptionStatus.PAST_DUE) {
            throw new InvalidSubscriptionTransitionException(status, "renew");
        }
        if (!periodEnd.isAfter(periodStart)) {
            throw new IllegalArgumentException("period must end after it starts");
        }
        status = SubscriptionStatus.ACTIVE;
        graceEndsAt = null;
        currentPeriodStart = periodStart;
        currentPeriodEnd = periodEnd;
        if (pendingPlan != null) {
            plan = pendingPlan;
            pendingPlan = null;
        }
        touch(now);
    }

    /** Downgrade Pro para Plus no fim do ciclo (ADR-0045 §5). @return false se já estava agendado */
    public boolean scheduleDowngrade(Plan target, Instant now) {
        if (status != SubscriptionStatus.ACTIVE || plan != Plan.PRO || target != Plan.PLUS) {
            throw new InvalidSubscriptionTransitionException(status, "scheduleDowngrade");
        }
        if (pendingPlan == target) {
            return false;
        }
        pendingPlan = target;
        touch(now);
        return true;
    }

    /** Desfaz o downgrade agendado. @return false se não havia */
    public boolean clearPendingPlan(Instant now) {
        if (pendingPlan == null) {
            return false;
        }
        pendingPlan = null;
        touch(now);
        return true;
    }

    /**
     * Fim do direito: TRIALING, CANCELED (fim do ciclo) ou PAST_DUE (fim da carência) para EXPIRED. Só vale depois do
     * prazo; antes dele, {@link InvalidSubscriptionTransitionException}.
     *
     * @return false se já estava EXPIRED
     */
    public boolean expire(Instant now) {
        if (status == SubscriptionStatus.EXPIRED) {
            return false;
        }
        if (status == SubscriptionStatus.ACTIVE || !isPastDeadline(now)) {
            throw new InvalidSubscriptionTransitionException(status, "expire");
        }
        status = SubscriptionStatus.EXPIRED;
        graceEndsAt = null;
        endedAt = now;
        touch(now);
        return true;
    }

    /**
     * O Workspace assinou durante o trial opt-in (ADR-0047 §5.2): a linha do trial termina, qualquer que seja o prazo
     * que ainda lhe restava, e a assinatura do provedor nasce em outra linha.
     *
     * @return false se já estava EXPIRED
     */
    public boolean convertTrial(Instant now) {
        if (status == SubscriptionStatus.EXPIRED) {
            return false;
        }
        if (origin != SubscriptionOrigin.TRIAL || status != SubscriptionStatus.TRIALING) {
            throw new InvalidSubscriptionTransitionException(status, "convertTrial");
        }
        status = SubscriptionStatus.EXPIRED;
        graceEndsAt = null;
        endedAt = now;
        touch(now);
        return true;
    }

    /**
     * Aplica o que o provedor diz (webhook, confirmação do checkout, troca de plano, cancelamento, reconciliação). O
     * provedor é a fonte do estado, mas quem o valida é o domínio (ADR-0047 §4.4):
     * <ul>
     *   <li>EXPIRED é terminal: nada muda;</li>
     *   <li>o fim no provedor expira na hora, mesmo antes do prazo local;</li>
     *   <li>só vale uma transição do ciclo de vida: um salto que ele não tem (TRIALING para PAST_DUE, PAST_DUE para
     *       CANCELED) lança {@link InvalidSubscriptionTransitionException}; quem aplica o estado do provedor o decompõe
     *       antes, por {@link #stepsTo}, em transições por ACTIVE, cada uma auditada;</li>
     *   <li>voltar a TRIALING só existe a partir de CANCELED (retomar um cancelamento feito durante o trial).</li>
     * </ul>
     * A carência nasce na primeira vez que se vê o PAST_DUE: {@code now} mais {@link #GRACE_PERIOD}.
     */
    public SubscriptionChange syncWithProvider(ProviderTerms terms, Instant now) {
        if (origin != SubscriptionOrigin.PROVIDER) {
            throw new InvalidSubscriptionTransitionException(status, "syncWithProvider");
        }
        SubscriptionStatus beforeStatus = status;
        Plan beforePlan = plan;
        Plan beforePending = pendingPlan;
        if (status == SubscriptionStatus.EXPIRED) {
            return SubscriptionChange.unchanged(beforeStatus, beforePlan, beforePending);
        }
        SubscriptionStatus target = terms.status();
        if (target == SubscriptionStatus.EXPIRED) {
            status = SubscriptionStatus.EXPIRED;
            graceEndsAt = null;
            endedAt = now;
            touch(now);
            return new SubscriptionChange(true, beforeStatus, beforePlan, beforePending);
        }
        if (!stepsTo(target).isEmpty() || !allowedDirectly(status, target)) {
            throw new InvalidSubscriptionTransitionException(status, "syncTo" + target);
        }
        if (!terms.periodEnd().isAfter(terms.periodStart())) {
            throw new IllegalArgumentException("period must end after it starts");
        }
        if (terms.periodEnd().isBefore(currentPeriodEnd)) {
            // Snapshot velho (um fetch feito antes de uma renovação já aplicada): o ciclo nunca regride. Trocas de plano,
            // cancelamentos e retomadas mantêm o fim do ciclo, e renovações o avançam: nenhum caso legítimo cai aqui.
            return SubscriptionChange.unchanged(beforeStatus, beforePlan, beforePending);
        }
        if (terms.plan() == Plan.FREE
                || (terms.pendingPlan() != null && (terms.plan() != Plan.PRO || terms.pendingPlan() != Plan.PLUS))) {
            throw new IllegalArgumentException("invalid plan or scheduled downgrade from the provider");
        }

        Instant newGrace = switch (target) {
            case PAST_DUE -> status == SubscriptionStatus.PAST_DUE ? graceEndsAt : now.plus(GRACE_PERIOD);
            default -> null;
        };
        boolean newCancel = switch (target) {
            case ACTIVE -> false;
            case CANCELED -> true;
            default -> terms.cancelAtPeriodEnd();
        };
        Money newPrice = terms.price() != null ? terms.price() : price;
        Plan newPending = target == SubscriptionStatus.CANCELED ? null : terms.pendingPlan();

        boolean changed = target != status || terms.plan() != plan || newPending != pendingPlan
                || newCancel != cancelAtPeriodEnd || !terms.periodStart().equals(currentPeriodStart)
                || !terms.periodEnd().equals(currentPeriodEnd) || !Objects.equals(newPrice, price)
                || !Objects.equals(newGrace, graceEndsAt);
        if (!changed) {
            return SubscriptionChange.unchanged(beforeStatus, beforePlan, beforePending);
        }
        status = target;
        plan = terms.plan();
        pendingPlan = newPending;
        cancelAtPeriodEnd = newCancel;
        currentPeriodStart = terms.periodStart();
        currentPeriodEnd = terms.periodEnd();
        price = newPrice;
        graceEndsAt = newGrace;
        touch(now);
        return new SubscriptionChange(true, beforeStatus, beforePlan, beforePending);
    }

    /**
     * Os estados intermediários até {@code target} quando o provedor saltou um passo do ciclo de vida: de TRIALING para
     * PAST_DUE, de PAST_DUE para CANCELED e de CANCELED para PAST_DUE (o provedor retomou e a cobrança falhou), o que de
     * fato aconteceu passa por ACTIVE. Vazio nos demais casos.
     */
    public List<SubscriptionStatus> stepsTo(SubscriptionStatus target) {
        boolean jump = (status == SubscriptionStatus.TRIALING && target == SubscriptionStatus.PAST_DUE)
                || (status == SubscriptionStatus.PAST_DUE && target == SubscriptionStatus.CANCELED)
                || (status == SubscriptionStatus.CANCELED && target == SubscriptionStatus.PAST_DUE);
        return jump ? List.of(SubscriptionStatus.ACTIVE) : List.of();
    }

    private static boolean allowedDirectly(SubscriptionStatus from, SubscriptionStatus to) {
        if (from == to) {
            return true;
        }
        return switch (from) {
            case TRIALING -> to == SubscriptionStatus.ACTIVE || to == SubscriptionStatus.CANCELED;
            case ACTIVE -> to == SubscriptionStatus.PAST_DUE || to == SubscriptionStatus.CANCELED;
            case PAST_DUE -> to == SubscriptionStatus.ACTIVE;
            case CANCELED -> to == SubscriptionStatus.ACTIVE || to == SubscriptionStatus.TRIALING;
            case EXPIRED -> false;
        };
    }

    /** Fim do direito: o fim do ciclo (TRIALING, CANCELED) ou da carência (PAST_DUE); sem prazo no ACTIVE/EXPIRED. */
    public Optional<Instant> deadline() {
        return switch (status) {
            case TRIALING, CANCELED -> Optional.of(currentPeriodEnd);
            case PAST_DUE -> Optional.of(graceEndsAt);
            case ACTIVE, EXPIRED -> Optional.empty();
        };
    }

    /** O prazo já passou em {@code now} (a borda conta como vencida). */
    public boolean isPastDeadline(Instant now) {
        return deadline().map(deadline -> !now.isBefore(deadline)).orElse(false);
    }

    /** Concede entitlements em {@code now}: não expirada e dentro do prazo (resolução pelas datas, ADR-0046 §2). */
    public boolean grantsAccess(Instant now) {
        return status != SubscriptionStatus.EXPIRED && !isPastDeadline(now);
    }

    private void touch(Instant now) {
        updatedAt = Objects.requireNonNull(now, "now");
    }

    public SubscriptionId id() { return id; }
    public WorkspaceId workspaceId() { return workspaceId; }
    public Plan plan() { return plan; }
    public SubscriptionStatus status() { return status; }
    public SubscriptionOrigin origin() { return origin; }
    public String catalogVersion() { return catalogVersion; }
    public Optional<Money> price() { return Optional.ofNullable(price); }
    public Instant currentPeriodStart() { return currentPeriodStart; }
    public Instant currentPeriodEnd() { return currentPeriodEnd; }
    public Optional<Instant> graceEndsAt() { return Optional.ofNullable(graceEndsAt); }
    public boolean cancelAtPeriodEnd() { return cancelAtPeriodEnd; }
    public Optional<Plan> pendingPlan() { return Optional.ofNullable(pendingPlan); }
    public Optional<Instant> endedAt() { return Optional.ofNullable(endedAt); }
    public UserId createdBy() { return createdBy; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }
    public long version() { return version; }
    public Optional<BillingProviderCode> provider() { return Optional.ofNullable(provider); }
    public Optional<String> providerSubscriptionId() { return Optional.ofNullable(providerSubscriptionId); }
    public Optional<String> providerCustomerId() { return Optional.ofNullable(providerCustomerId); }
}
