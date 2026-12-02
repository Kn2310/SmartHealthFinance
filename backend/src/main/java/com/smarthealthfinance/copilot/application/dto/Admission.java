package com.smarthealthfinance.copilot.application.dto;

import com.smarthealthfinance.copilot.domain.enums.AdmissionCode;
import com.smarthealthfinance.copilot.domain.enums.QuotaWindow;
import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Decisão de admissão (ADR-0039 §13). {@code retryAfter} só com {@code RATE_LIMITED} (vira {@code Retry-After} na API
 * da 8.2); {@code resetsAt}, {@code window} e {@code plan} só com {@code QUOTA_EXCEEDED} (a data de liberação do estado
 * "Limite", o limite que esgotou e o plano do Workspace, ADR-0046 §8).
 */
public record Admission(AdmissionCode code, WorkspaceId workspaceId, UserId userId, Duration retryAfter,
                        Instant resetsAt, QuotaWindow window, String plan) {

    public Admission {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(userId, "userId");
    }

    /** Sem janela de quota nem plano. */
    public Admission(AdmissionCode code, WorkspaceId workspaceId, UserId userId, Duration retryAfter,
                     Instant resetsAt) {
        this(code, workspaceId, userId, retryAfter, resetsAt, null, null);
    }

    public boolean admitted() {
        return code == AdmissionCode.ADMITTED;
    }

    public Optional<Duration> retryAfterValue() {
        return Optional.ofNullable(retryAfter);
    }

    public Optional<Instant> resetsAtValue() {
        return Optional.ofNullable(resetsAt);
    }
}
