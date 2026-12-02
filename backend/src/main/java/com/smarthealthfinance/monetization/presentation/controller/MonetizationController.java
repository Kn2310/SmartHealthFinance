package com.smarthealthfinance.monetization.presentation.controller;

import com.smarthealthfinance.monetization.application.usecase.GetPlans;
import com.smarthealthfinance.monetization.application.usecase.GetSubscription;
import com.smarthealthfinance.monetization.application.usecase.StartTrial;
import com.smarthealthfinance.monetization.presentation.dto.response.MonetizationResponses.PlanCatalogResponse;
import com.smarthealthfinance.monetization.presentation.dto.response.MonetizationResponses.SubscriptionResponse;
import com.smarthealthfinance.shared.presentation.error.ApiError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

/** Planos, assinatura e trial do Workspace (ADR-0046 §5). Checkout, portal e cancelamento: Parte C. */
@RestController
@Tag(name = "Monetization")
public class MonetizationController {

    private final GetPlans getPlans;
    private final GetSubscription getSubscription;
    private final StartTrial startTrial;

    public MonetizationController(GetPlans getPlans, GetSubscription getSubscription, StartTrial startTrial) {
        this.getPlans = getPlans;
        this.getSubscription = getSubscription;
        this.startTrial = startTrial;
    }

    @GetMapping("/api/v1/plans")
    @Operation(operationId = "listPlans", summary = "Catálogo de planos vigente: preços e limites (provisórios)")
    @ApiResponse(responseCode = "200", description = "Catálogo, com a versão e se os números são provisórios")
    public PlanCatalogResponse plans() {
        return PlanCatalogResponse.from(getPlans.execute());
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/subscription")
    @Operation(operationId = "getSubscription",
            summary = "Plano, estado, ciclo e entitlements do Workspace (Free quando não há assinatura vigente)")
    @ApiResponse(responseCode = "200", description = "Assinatura efetiva do Workspace")
    @ApiResponse(responseCode = "404", description = "WORKSPACE_NOT_FOUND",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public SubscriptionResponse subscription(@PathVariable UUID workspaceId) {
        return SubscriptionResponse.from(getSubscription.execute(workspaceId));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/subscription/trial")
    @Operation(operationId = "startTrial",
            summary = "Inicia o trial do Plus (uma vez por Workspace, sem cartão); repetir em trial vigente é idempotente")
    @ApiResponse(responseCode = "201", description = "Trial criado")
    @ApiResponse(responseCode = "200", description = "Já estava em trial (idempotente)")
    @ApiResponse(responseCode = "404", description = "WORKSPACE_NOT_FOUND",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "TRIAL_NOT_AVAILABLE (trial já usado ou assinatura vigente)",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<SubscriptionResponse> trial(@PathVariable UUID workspaceId) {
        StartTrial.Result result = startTrial.execute(workspaceId);
        SubscriptionResponse body = SubscriptionResponse.from(result.view());
        if (!result.created()) {
            return ResponseEntity.ok(body);
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/v1/workspaces/" + workspaceId + "/subscription"))
                .body(body);
    }
}
