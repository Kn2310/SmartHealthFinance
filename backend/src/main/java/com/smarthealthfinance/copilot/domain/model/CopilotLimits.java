package com.smarthealthfinance.copilot.domain.model;

import java.time.ZoneId;
import java.util.Objects;

/**
 * O que sobrou de configuração fixa do Copilot (ADR-0046 §8): se ele está ligado e o fuso de negócio das janelas de
 * quota. Os limites (perguntas por dia e por mês, tokens, rate limit) vêm dos entitlements do plano do Workspace.
 * {@code enabled=false} desliga o Copilot sem afetar o resto do produto (runbook).
 */
public record CopilotLimits(boolean enabled, ZoneId zone) {

    public CopilotLimits {
        Objects.requireNonNull(zone, "zone");
    }
}
