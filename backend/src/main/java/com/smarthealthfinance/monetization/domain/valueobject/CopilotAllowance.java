package com.smarthealthfinance.monetization.domain.valueobject;

/**
 * Limites do Copilot de um plano que tem a chave {@code COPILOT} (ADR-0045 §2): perguntas por dia e por mês e tokens de
 * entrada por mês (por Workspace, no fuso de negócio) e perguntas por minuto (por pessoa).
 */
public record CopilotAllowance(int dailyQuestions, int monthlyQuestions, long monthlyInputTokens,
                               int ratePerMinute) {

    public CopilotAllowance {
        if (dailyQuestions < 0 || monthlyQuestions < 0 || monthlyInputTokens < 0 || ratePerMinute < 0) {
            throw new IllegalArgumentException("copilot allowance must not be negative");
        }
    }
}
