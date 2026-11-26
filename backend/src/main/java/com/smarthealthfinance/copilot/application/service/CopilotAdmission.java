package com.smarthealthfinance.copilot.application.service;

import com.smarthealthfinance.consents.application.port.ConsentReader;
import com.smarthealthfinance.consents.domain.enums.ConsentPurpose;
import com.smarthealthfinance.copilot.application.dto.Admission;
import com.smarthealthfinance.copilot.application.port.EntryContextResolver;
import com.smarthealthfinance.copilot.application.port.RateLimiter;
import com.smarthealthfinance.copilot.domain.enums.AdmissionCode;
import com.smarthealthfinance.copilot.domain.enums.QuotaWindow;
import com.smarthealthfinance.copilot.domain.model.CopilotLimits;
import com.smarthealthfinance.copilot.domain.model.EntryContext;
import com.smarthealthfinance.identity.application.service.CurrentUserService;
import com.smarthealthfinance.identity.application.service.WorkspaceAccessGuard;
import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.port.EntitlementReader;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Portão do Copilot antes de qualquer dado ir ao provedor (ADR-0039 §10, §13; ADR-0040 §4; ADR-0046 §8): Workspace
 * (membership) → Copilot ligado → entitlement {@code COPILOT} do plano → consentimento {@code COPILOT_DATA_USE} →
 * contexto de entrada → rate limit por pessoa → quotas do Workspace no fuso de negócio. O paywall vem antes do pedido de
 * consentimento. Os limites (quotas e rate limit) são os do plano; a leitura dos entitlements falhando fecha o
 * Copilot ({@code UNAVAILABLE}). O contexto é validado antes do rate limit para um alvo inválido não gastar quota. As
 * quotas contam no usage ledger (Postgres) por {@link QuotaUsage}; o Redis só guarda o token bucket.
 */
@Service
public class CopilotAdmission {

    private final CurrentUserService currentUser;
    private final WorkspaceAccessGuard accessGuard;
    private final EntitlementReader entitlements;
    private final ConsentReader consents;
    private final EntryContextResolver contexts;
    private final RateLimiter rateLimiter;
    private final QuotaUsage quota;
    private final CopilotLimits limits;
    private final MeterRegistry meters;

    public CopilotAdmission(CurrentUserService currentUser, WorkspaceAccessGuard accessGuard,
                            EntitlementReader entitlements, ConsentReader consents, EntryContextResolver contexts, RateLimiter rateLimiter, QuotaUsage quota,
                            CopilotLimits limits, MeterRegistry meters) {
        this.currentUser = currentUser;
        this.accessGuard = accessGuard;
        this.entitlements = entitlements;
        this.consents = consents;
        this.contexts = contexts;
        this.rateLimiter = rateLimiter;
        this.quota = quota;
        this.limits = limits;
        this.meters = meters;
    }

    /** Autentica e confere a membership: a única etapa que a API faz antes da idempotência (ADR-0040 §4). */
    public Member requireMember(UUID workspaceId) {
        WorkspaceId workspace = new WorkspaceId(workspaceId);
        UserId user = currentUser.requireCurrentUserId();
        accessGuard.requireMember(user, workspace);
        return new Member(workspace, user);
    }

    /** A pessoa autenticada e o Workspace de que ela é membro. */
    public record Member(WorkspaceId workspaceId, UserId userId) {
    }

    /** Sem contexto de entrada. */
    public Admission admit(UUID workspaceId) {
        return admit(workspaceId, null);
    }

    /**
     * Sem transação envolvendo o todo: cada leitura tem a própria, e a chamada ao Redis nunca segura uma conexão do
     * banco.
     *
     * @param context contexto de entrada, ou nulo
     * @throws com.smarthealthfinance.identity.application.exception.WorkspaceNotFoundException sem membership
     * @throws com.smarthealthfinance.copilot.application.exception.ContextNotFoundException alvo do contexto fora do
     *         Workspace
     */
    public Admission admit(UUID workspaceId, EntryContext context) {
        Member member = requireMember(workspaceId);
        Admission admission = decide(member.workspaceId(), member.userId(), context);
        meters.counter("shf.copilot.admission", "code", admission.code().name()).increment();
        return admission;
    }

    private static Admission exceeded(WorkspaceId workspace, UserId user, Instant resetsAt, QuotaWindow window,
                                      String plan) {
        return new Admission(AdmissionCode.QUOTA_EXCEEDED, workspace, user, null, resetsAt, window, plan);
    }

    private Admission decide(WorkspaceId workspace, UserId user, EntryContext context) {
        if (!limits.enabled()) {
            return new Admission(AdmissionCode.UNAVAILABLE, workspace, user, null, null);
        }
        Entitlements plan;
        try {
            plan = entitlements.current(workspace);
        } catch (RuntimeException e) {
            meters.counter("shf.entitlement.read.failed", "consumer", "COPILOT").increment();
            return new Admission(AdmissionCode.UNAVAILABLE, workspace, user, null, null);
        }
        CopilotAllowance allowance = plan.copilot();
        if (allowance == null) {
            meters.counter("shf.entitlement.denied", "entitlement", "COPILOT").increment();
            return new Admission(AdmissionCode.ENTITLEMENT_REQUIRED, workspace, user, null, null);
        }
        if (!consents.isActive(workspace, user, ConsentPurpose.COPILOT_DATA_USE)) {
            return new Admission(AdmissionCode.CONSENT_REQUIRED, workspace, user, null, null);
        }
        if (context != null) {
            contexts.verify(workspace.value(), context);
        }

        // Capacidade = ratePerMinute; recarga = 60 s ÷ ratePerMinute (Plus: 3 e 20 s; Pro: 6 e 10 s).
        RateLimiter.Decision rate = rateLimiter.tryAcquire(workspace, user, allowance.ratePerMinute(),
                Duration.ofSeconds(60).dividedBy(allowance.ratePerMinute()));
        switch (rate.status()) {
            case UNAVAILABLE -> {
                return new Admission(AdmissionCode.UNAVAILABLE, workspace, user, null, null);
            }
            case DENIED -> {
                return new Admission(AdmissionCode.RATE_LIMITED, workspace, user, rate.retryAfter(), null);
            }
            case ALLOWED -> {
                // segue para as quotas
            }
        }

        QuotaUsage.Snapshot usage = quota.questions(workspace, allowance);
        String planName = plan.plan().name();
        if (usage.month().exhausted()) {
            return exceeded(workspace, user, usage.month().resetsAt(), QuotaWindow.MONTH, planName);
        }
        if (quota.monthlyInputTokensExhausted(workspace, allowance)) {
            return exceeded(workspace, user, usage.month().resetsAt(), QuotaWindow.TOKENS, planName);
        }
        if (usage.day().exhausted()) {
            return exceeded(workspace, user, usage.day().resetsAt(), QuotaWindow.DAY, planName);
        }
        return new Admission(AdmissionCode.ADMITTED, workspace, user, null, null);
    }
}
