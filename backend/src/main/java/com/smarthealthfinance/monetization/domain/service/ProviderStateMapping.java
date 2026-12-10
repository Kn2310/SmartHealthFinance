package com.smarthealthfinance.monetization.domain.service;

import com.smarthealthfinance.monetization.domain.enums.ProviderState;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;

import java.util.Optional;

/**
 * Estado do provedor para o do domínio (ADR-0047 §4.4), função pura. Quem valida e audita a transição é a
 * {@code Subscription}. Vazio significa "sem assinatura ainda" ({@code INCOMPLETE}: o checkout não terminou) ou "não
 * usado" ({@code PAUSED}: o pause não é oferecido): o chamador não muda nada.
 */
public final class ProviderStateMapping {

    private ProviderStateMapping() {
    }

    public static Optional<SubscriptionStatus> toStatus(ProviderState state, boolean cancelAtPeriodEnd) {
        return switch (state) {
            // Cancelar durante o trial: o direito vai até o fim do trial (CANCELED); retomar volta a TRIALING.
            case TRIALING -> Optional.of(cancelAtPeriodEnd ? SubscriptionStatus.CANCELED : SubscriptionStatus.TRIALING);
            case ACTIVE -> Optional.of(cancelAtPeriodEnd ? SubscriptionStatus.CANCELED : SubscriptionStatus.ACTIVE);
            case PAST_DUE -> Optional.of(SubscriptionStatus.PAST_DUE);
            case CANCELED, UNPAID, INCOMPLETE_EXPIRED -> Optional.of(SubscriptionStatus.EXPIRED);
            case INCOMPLETE, PAUSED -> Optional.empty();
        };
    }
}
