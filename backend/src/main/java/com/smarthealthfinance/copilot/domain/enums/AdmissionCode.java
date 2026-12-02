package com.smarthealthfinance.copilot.domain.enums;

/**
 * Decisão de admissão de uma pergunta, antes de qualquer dado ir ao provedor (ADR-0039 §10, §13).
 * {@code UNAVAILABLE}: Copilot desligado, rate limit indisponível ou leitura dos entitlements falhando (falha
 * fechada). {@code ENTITLEMENT_REQUIRED}: o plano do Workspace não inclui o Copilot (ADR-0046 §8).
 */
public enum AdmissionCode {
    ADMITTED,
    ENTITLEMENT_REQUIRED,
    CONSENT_REQUIRED,
    RATE_LIMITED,
    QUOTA_EXCEEDED,
    UNAVAILABLE
}
