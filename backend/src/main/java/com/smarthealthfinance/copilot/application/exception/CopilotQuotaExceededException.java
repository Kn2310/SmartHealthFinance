package com.smarthealthfinance.copilot.application.exception;

import com.smarthealthfinance.copilot.domain.enums.QuotaWindow;

import java.time.Instant;

/**
 * Quota do Workspace esgotada (ADR-0040 §4): 429 {@code COPILOT_QUOTA_EXCEEDED} com {@code resetsAt} no corpo e, em
 * {@code details}, o limite que esgotou ({@code window}) e o plano ({@code plan}, ADR-0046 §8).
 */
public final class CopilotQuotaExceededException extends RuntimeException {

    private final Instant resetsAt;
    private final QuotaWindow window;
    private final String plan;

    public CopilotQuotaExceededException(Instant resetsAt, QuotaWindow window, String plan) {
        super("CopilotQuotaExceededException");
        this.resetsAt = resetsAt;
        this.window = window;
        this.plan = plan;
    }

    public CopilotQuotaExceededException(Instant resetsAt) {
        this(resetsAt, null, null);
    }

    public Instant resetsAt() {
        return resetsAt;
    }

    /** O limite que esgotou; nulo se desconhecido. */
    public QuotaWindow window() {
        return window;
    }

    /** O plano do Workspace; nulo se desconhecido. */
    public String plan() {
        return plan;
    }
}
