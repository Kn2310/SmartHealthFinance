package com.smarthealthfinance.monetization.presentation.controller;

import com.smarthealthfinance.monetization.application.usecase.CancelSubscription;
import com.smarthealthfinance.monetization.application.usecase.ChangePlan;
import com.smarthealthfinance.monetization.application.usecase.ConfirmCheckout;
import com.smarthealthfinance.monetization.application.usecase.CreatePaymentMethodSession;
import com.smarthealthfinance.monetization.application.usecase.ResumeSubscription;
import com.smarthealthfinance.monetization.application.usecase.StartCheckout;
import com.smarthealthfinance.monetization.presentation.dto.request.BillingRequests.PlanChoiceRequest;
import com.smarthealthfinance.monetization.presentation.dto.response.BillingResponses.CheckoutSessionResponse;
import com.smarthealthfinance.monetization.presentation.dto.response.BillingResponses.PaymentMethodSessionResponse;
import com.smarthealthfinance.monetization.presentation.dto.response.MonetizationResponses.SubscriptionResponse;
import com.smarthealthfinance.shared.presentation.error.ApiError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Assinar, trocar de plano, cancelar e trocar o cartão (ADR-0047 §5). Todas exigem membership (regra do 404) e aceitam
 * {@code Idempotency-Key}, repassada ao provedor. Falha do provedor: 503 {@code BILLING_UNAVAILABLE}, sem mudar nada.
 */
@RestController
@Tag(name = "Billing")
public class BillingController {

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final String BASE = "/api/v1/workspaces/{workspaceId}";

    private final StartCheckout startCheckout;
    private final ConfirmCheckout confirmCheckout;
    private final ChangePlan changePlan;
    private final CancelSubscription cancelSubscription;
    private final ResumeSubscription resumeSubscription;
    private final CreatePaymentMethodSession paymentMethodSession;

    public BillingController(StartCheckout startCheckout, ConfirmCheckout confirmCheckout, ChangePlan changePlan,
                             CancelSubscription cancelSubscription, ResumeSubscription resumeSubscription,
                             CreatePaymentMethodSession paymentMethodSession) {
        this.startCheckout = startCheckout;
        this.confirmCheckout = confirmCheckout;
        this.changePlan = changePlan;
        this.cancelSubscription = cancelSubscription;
        this.resumeSubscription = resumeSubscription;
        this.paymentMethodSession = paymentMethodSession;
    }

    @PostMapping(BASE + "/billing/checkout")
    @Operation(operationId = "startCheckout",
            summary = "Cria a sessão de checkout hospedado do plano; a URL de volta é montada no backend")
    @ApiResponse(responseCode = "201", description = "Sessão criada: redirecione a pessoa para a url")
    @ApiResponse(responseCode = "404", description = "WORKSPACE_NOT_FOUND",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "SUBSCRIPTION_ACTIVE (já há assinatura paga: troque de plano)",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "BILLING_UNAVAILABLE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<CheckoutSessionResponse> checkout(
            @PathVariable UUID workspaceId,
            @Parameter(description = "Repassada ao provedor como chave de idempotência")
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody PlanChoiceRequest request) {
        StartCheckout.Result result = startCheckout.execute(workspaceId, request.toPlan(), idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new CheckoutSessionResponse(result.url(), result.expiresAt()));
    }

    @PostMapping(BASE + "/billing/checkout/{sessionId}/confirm")
    @Operation(operationId = "confirmCheckout",
            summary = "Confirma o checkout no retorno: busca a sessão no provedor e aplica (idempotente com o webhook)")
    @ApiResponse(responseCode = "200", description = "Assinatura criada ou já aplicada")
    @ApiResponse(responseCode = "202", description = "A sessão ainda não foi paga; o corpo é o estado atual")
    @ApiResponse(responseCode = "404", description = "WORKSPACE_NOT_FOUND ou CHECKOUT_NOT_FOUND (inclui sessão de outro "
            + "Workspace)", content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "SUBSCRIPTION_ACTIVE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "BILLING_UNAVAILABLE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<SubscriptionResponse> confirm(@PathVariable UUID workspaceId,
                                                        @PathVariable String sessionId) {
        ConfirmCheckout.Result result = confirmCheckout.execute(workspaceId, sessionId);
        SubscriptionResponse body = SubscriptionResponse.from(result.view());
        return result.completed() ? ResponseEntity.ok(body) : ResponseEntity.status(HttpStatus.ACCEPTED).body(body);
    }

    @PostMapping(BASE + "/subscription/plan")
    @Operation(operationId = "changePlan",
            summary = "Troca o plano: upgrade imediato (diferença cobrada) ou downgrade agendado para o fim do ciclo")
    @ApiResponse(responseCode = "200", description = "Estado depois da troca (idempotente: repetir o plano não muda nada)")
    @ApiResponse(responseCode = "404", description = "WORKSPACE_NOT_FOUND",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "SUBSCRIPTION_NOT_ACTIVE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "BILLING_UNAVAILABLE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public SubscriptionResponse plan(
            @PathVariable UUID workspaceId,
            @Parameter(description = "Repassada ao provedor como chave de idempotência")
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody PlanChoiceRequest request) {
        return SubscriptionResponse.from(changePlan.execute(workspaceId, request.toPlan(), idempotencyKey));
    }

    @PostMapping(BASE + "/subscription/cancel")
    @Operation(operationId = "cancelSubscription",
            summary = "Cancela no fim do ciclo (sem reembolso); idempotente")
    @ApiResponse(responseCode = "200", description = "Assinatura CANCELED até o fim do ciclo")
    @ApiResponse(responseCode = "404", description = "WORKSPACE_NOT_FOUND",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "SUBSCRIPTION_NOT_ACTIVE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "BILLING_UNAVAILABLE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public SubscriptionResponse cancel(
            @PathVariable UUID workspaceId,
            @Parameter(description = "Repassada ao provedor como chave de idempotência")
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey) {
        return SubscriptionResponse.from(cancelSubscription.execute(workspaceId, idempotencyKey));
    }

    @PostMapping(BASE + "/subscription/resume")
    @Operation(operationId = "resumeSubscription",
            summary = "Desfaz o cancelamento antes do fim do ciclo; idempotente")
    @ApiResponse(responseCode = "200", description = "Assinatura ACTIVE")
    @ApiResponse(responseCode = "404", description = "WORKSPACE_NOT_FOUND",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "SUBSCRIPTION_NOT_ACTIVE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "BILLING_UNAVAILABLE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public SubscriptionResponse resume(
            @PathVariable UUID workspaceId,
            @Parameter(description = "Repassada ao provedor como chave de idempotência")
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey) {
        return SubscriptionResponse.from(resumeSubscription.execute(workspaceId, idempotencyKey));
    }

    @PostMapping(BASE + "/billing/payment-method")
    @Operation(operationId = "createPaymentMethodSession",
            summary = "URL da página hospedada para trocar o cartão (nada de cartão passa pelo app)")
    @ApiResponse(responseCode = "200", description = "Sessão criada: redirecione a pessoa para a url")
    @ApiResponse(responseCode = "404", description = "WORKSPACE_NOT_FOUND",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "SUBSCRIPTION_NOT_ACTIVE (o Workspace nunca assinou)",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "BILLING_UNAVAILABLE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public PaymentMethodSessionResponse paymentMethod(@PathVariable UUID workspaceId) {
        return new PaymentMethodSessionResponse(paymentMethodSession.execute(workspaceId));
    }
}
