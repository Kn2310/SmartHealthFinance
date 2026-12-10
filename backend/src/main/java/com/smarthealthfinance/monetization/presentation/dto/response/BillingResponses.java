package com.smarthealthfinance.monetization.presentation.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/** Respostas das ações de cobrança (ADR-0047 §5). Só URLs hospedadas pelo provedor: nada de pagamento passa pelo app. */
public final class BillingResponses {

    private BillingResponses() {
    }

    /** @param url para onde redirecionar a pessoa; a sessão expira em {@code expiresAt} */
    @Schema(name = "CheckoutSession")
    public record CheckoutSessionResponse(String url, Instant expiresAt) {
    }

    /** @param url a página hospedada para trocar o cartão */
    @Schema(name = "PaymentMethodSession")
    public record PaymentMethodSessionResponse(String url) {
    }
}
