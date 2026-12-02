package com.smarthealthfinance.monetization.domain.valueobject;

/**
 * O que o plano mostra dos Insights (ADR-0045 §2, §3). Com {@code full} não há corte e os dois limites são nulos; sem
 * {@code full}, {@code visibleLimit} são os primeiros ativos visíveis e {@code riskAlertBonus} os alertas de risco
 * extras.
 */
public record InsightsAllowance(boolean full, Integer visibleLimit, Integer riskAlertBonus) {

    public InsightsAllowance {
        if (full) {
            if (visibleLimit != null || riskAlertBonus != null) {
                throw new IllegalArgumentException("full insights have no limits");
            }
        } else if (visibleLimit == null || riskAlertBonus == null || visibleLimit < 0 || riskAlertBonus < 0) {
            throw new IllegalArgumentException("limited insights need non-negative limits");
        }
    }

    public static InsightsAllowance unlimited() {
        return new InsightsAllowance(true, null, null);
    }

    public static InsightsAllowance limited(int visibleLimit, int riskAlertBonus) {
        return new InsightsAllowance(false, visibleLimit, riskAlertBonus);
    }
}
