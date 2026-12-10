package com.smarthealthfinance.monetization.application.port;

import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.exception.BillingUnavailableException;
import com.smarthealthfinance.monetization.application.exception.ProviderObjectNotFoundException;
import com.smarthealthfinance.monetization.application.exception.InvalidWebhookException;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.ProviderState;
import com.smarthealthfinance.shared.domain.Money;

import java.time.Instant;

/**
 * Porta do provedor de pagamento (ADR-0047 §2). O resto do módulo não conhece o provedor: só estes tipos neutros. Dois
 * adapters: o da Stripe (sandbox) e o simulado, padrão de CI, testes e local. Nenhuma operação recebe ou devolve dado de
 * cartão. Toda falha de rede, timeout ou 5xx vira {@link BillingUnavailableException}; um objeto inexistente no
 * provedor vira {@link ProviderObjectNotFoundException}.
 */
public interface BillingProvider {

    /** O provedor que as assinaturas e os eventos deste adapter carregam. */
    BillingProviderCode code();

    /**
     * Cria a sessão de checkout hospedado (e o cliente do Workspace, se {@code customerRef} for nulo).
     *
     * @throws BillingUnavailableException provedor fora ou preços fora do catálogo
     */
    CheckoutStarted startCheckout(CheckoutRequest request);

    /**
     * O resultado de uma sessão de checkout: de qual Workspace ela é e a assinatura criada, se já foi paga.
     *
     * @throws ProviderObjectNotFoundException a sessão não existe
     */
    CheckoutResult checkoutResult(String sessionId);

    /**
     * Troca o plano da assinatura: upgrade imediato com cobrança da diferença, ou downgrade no fim do ciclo.
     *
     * @param idempotencyKey repassada ao provedor; nula se o chamador não mandou
     */
    ProviderSubscription changePlan(String subscriptionRef, Plan plan, ChangeMode when, String idempotencyKey);

    ProviderSubscription cancelAtPeriodEnd(String subscriptionRef, String idempotencyKey);

    ProviderSubscription resume(String subscriptionRef, String idempotencyKey);

    /** URL da página hospedada para trocar o cartão; nada de cartão passa pelo app. */
    String paymentMethodSession(String customerRef, String returnUrl);

    /** O estado atual da assinatura no provedor (webhooks e reconciliação). */
    ProviderSubscription fetch(String subscriptionRef);

    /**
     * Verifica a assinatura HMAC do corpo cru (com tolerância contra replay) e extrai o essencial do evento.
     *
     * @throws InvalidWebhookException assinatura ausente, inválida ou fora da tolerância; corpo ilegível
     */
    ProviderEvent verifyAndParse(byte[] rawBody, String signatureHeader);

    enum ChangeMode {
        IMMEDIATE,
        AT_PERIOD_END
    }

    /**
     * @param payerId     quem pediu o checkout; vai em {@code metadata} para que o webhook saiba de quem é a assinatura
     *                    quando a confirmação no retorno não acontece
     * @param payerEmail  vai só ao provedor, ao criar o cliente
     * @param customerRef cliente já criado para o Workspace, ou nulo
     * @param trialEnd    fim do trial vigente (a primeira cobrança cai aí), ou nulo para cobrar na hora
     */
    record CheckoutRequest(WorkspaceId workspaceId, UserId payerId, Plan plan, String payerEmail,
                           String customerRef, Instant trialEnd, ReturnUrls urls, String idempotencyKey) {
    }

    /** {@code success} leva o marcador {@code {CHECKOUT_SESSION_ID}}, que o provedor preenche no redirecionamento. */
    record ReturnUrls(String success, String cancel) {
    }

    record CheckoutStarted(String sessionId, String url, Instant expiresAt, String customerRef) {
    }

    /** @param subscription nulo se a sessão ainda não foi concluída e paga */
    record CheckoutResult(WorkspaceId workspaceId, ProviderSubscription subscription) {
    }

    /**
     * Snapshot neutro da assinatura no provedor (ADR-0047 §2).
     *
     * @param workspaceId   o Workspace que o provedor guarda em {@code metadata}; nulo se ausente
     * @param initiatedBy   quem pediu o checkout, também de {@code metadata}; nulo se ausente
     * @param scheduledPlan o plano do downgrade agendado, ou nulo
     * @param trialEnd      fim do trial no provedor, ou nulo
     * @param price         preço cobrado por ciclo (BRL), do Price que o provedor usa; nulo se desconhecido
     */
    record ProviderSubscription(String ref, String customerRef, WorkspaceId workspaceId, UserId initiatedBy,
                                Plan plan, ProviderState state, Instant periodStart, Instant periodEnd,
                                boolean cancelAtPeriodEnd, Plan scheduledPlan, Instant trialEnd, Money price) {
    }

    /**
     * Um evento do provedor sem o corpo.
     *
     * @param objectRef a assinatura a que o evento se refere (a sessão, no {@code checkout.session.completed}); nulo se
     *                  o tipo não traz objeto conhecido
     */
    record ProviderEvent(String id, String type, String objectRef, boolean livemode) {
    }
}
