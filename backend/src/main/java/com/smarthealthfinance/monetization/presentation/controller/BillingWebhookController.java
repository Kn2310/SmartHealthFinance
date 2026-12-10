package com.smarthealthfinance.monetization.presentation.controller;

import com.smarthealthfinance.monetization.application.exception.InvalidWebhookException;
import com.smarthealthfinance.monetization.application.usecase.ReceiveBillingWebhook;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Webhook do provedor de billing (ADR-0047 §6). Fora de {@code /api/v1} e do contrato público: sem autenticação de
 * usuário nem CSRF, vale só a assinatura HMAC do corpo cru. Lê no máximo 64 KiB. Grava o evento e responde 200 na hora; o
 * processamento é do job.
 */
@RestController
@Hidden
public class BillingWebhookController {

    /** Corpo cru máximo (ADR-0047 §6.2). */
    public static final int MAX_BODY_BYTES = 64 * 1024;

    private final ReceiveBillingWebhook receive;

    public BillingWebhookController(ReceiveBillingWebhook receive) {
        this.receive = receive;
    }

    @PostMapping("/webhooks/billing/stripe")
    public ResponseEntity<Void> stripe(HttpServletRequest request,
                                       @RequestHeader(name = "Stripe-Signature", required = false) String signature)
            throws IOException {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw new InvalidWebhookException(InvalidWebhookException.Reason.TOO_LARGE);
        }
        byte[] body = readLimited(request.getInputStream());
        receive.execute(body, signature);
        return ResponseEntity.ok().build();
    }

    /** Lê o corpo até o limite; um byte a mais já é "grande demais" (o corpo nunca é carregado inteiro). */
    private static byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            if (out.size() > MAX_BODY_BYTES) {
                throw new InvalidWebhookException(InvalidWebhookException.Reason.TOO_LARGE);
            }
        }
        return out.toByteArray();
    }
}
