package com.smarthealthfinance.monetization.infrastructure.billing.stripe;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.exception.BillingUnavailableException;
import com.smarthealthfinance.monetization.application.exception.InvalidWebhookException;
import com.smarthealthfinance.monetization.application.exception.ProviderObjectNotFoundException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.ProviderState;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.infrastructure.billing.BillingMetrics;
import com.smarthealthfinance.shared.domain.Money;
import com.stripe.StripeClient;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.Customer;
import com.stripe.model.Event;
import com.stripe.model.Subscription;
import com.stripe.model.SubscriptionItem;
import com.stripe.model.SubscriptionSchedule;
import com.stripe.model.billingportal.Session;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.CustomerCreateParams;
import com.stripe.param.SubscriptionScheduleCreateParams;
import com.stripe.param.SubscriptionScheduleUpdateParams;
import com.stripe.param.SubscriptionUpdateParams;
import com.stripe.param.billingportal.SessionCreateParams;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

/**
 * Adapter da Stripe, só sandbox (ADR-0047 §1 a §7). Único lugar que conhece o SDK {@code stripe-java}: o resto do módulo
 * fala com a porta {@link BillingProvider}. Checkout hospedado de assinatura só com cartão, troca de plano (upgrade com
 * {@code always_invoice}, downgrade por subscription schedule), cancelamento no fim do ciclo, portal para trocar o cartão
 * e verificação do webhook. Nenhum dado de cartão passa pelo app. Falha da API vira {@link BillingUnavailableException};
 * logs só com status e código (os ids da Stripe só em debug).
 */
public class StripeBillingProvider implements BillingProvider {

    private static final Logger log = LoggerFactory.getLogger(StripeBillingProvider.class);
    /** Chave de idempotência da criação do cliente: uma por Workspace, igual em qualquer repetição. */
    static final String CUSTOMER_KEY_PREFIX = "shf:customer:";
    private static final Currency BRL = Currency.getInstance("BRL");
    /** Entre uma verificação de Prices que falhou e a próxima, para não martelar a Stripe a cada pedido. */
    private static final Duration PRICE_RECHECK = Duration.ofSeconds(30);

    private final StripeClient client;
    private final StripePrices prices;
    private final PlanCatalog catalog;
    private final BillingMetrics metrics;
    private final JsonMapper json;
    private final Clock clock;
    private final String webhookSecret;
    private final Duration webhookTolerance;

    private boolean pricesValid;
    private Instant lastPriceCheck;

    StripeBillingProvider(StripeClient client, StripePrices prices, PlanCatalog catalog, BillingMetrics metrics,
                          JsonMapper json, Clock clock, String webhookSecret, Duration webhookTolerance) {
        this.client = client;
        this.prices = prices;
        this.catalog = catalog;
        this.metrics = metrics;
        this.json = json;
        this.clock = clock;
        this.webhookSecret = webhookSecret;
        this.webhookTolerance = webhookTolerance;
    }

    @Override
    public BillingProviderCode code() {
        return BillingProviderCode.STRIPE;
    }

    /**
     * Compara os Prices com o catálogo (na subida). Nunca lança: falha da Stripe ou divergência deixam o checkout e a
     * troca de plano fechados, com log e métrica, e a próxima ação tenta de novo.
     */
    public void validatePrices() {
        try {
            ensurePrices();
            log.info("Stripe prices match the plan catalog");
        } catch (BillingUnavailableException e) {
            log.error("Stripe prices not validated: checkout and plan changes stay closed");
        }
    }

    // --- porta ---------------------------------------------------------------------------------------------------

    @Override
    public String createCustomer(WorkspaceId workspaceId, String payerEmail) {
        CustomerCreateParams.Builder customer = CustomerCreateParams.builder()
                .putMetadata("workspaceId", workspaceId.value().toString());
        if (payerEmail != null) {
            customer.setEmail(payerEmail);
        }
        Customer created = call("createCustomer", false, () -> client.v1().customers().create(customer.build(),
                options(CUSTOMER_KEY_PREFIX + workspaceId.value())));
        return created.getId();
    }

    @Override
    public CheckoutStarted startCheckout(CheckoutRequest request) {
        ensurePrices();
        String customerId = request.customerRef();
        String workspace = request.workspaceId().value().toString();
        com.stripe.param.checkout.SessionCreateParams.SubscriptionData.Builder subscriptionData =
                com.stripe.param.checkout.SessionCreateParams.SubscriptionData.builder()
                        .putMetadata("workspaceId", workspace)
                        .putMetadata("plan", request.plan().name());
        if (request.trialEnd() != null) {
            subscriptionData.setTrialEnd(request.trialEnd().getEpochSecond());
        }
        com.stripe.param.checkout.SessionCreateParams params = com.stripe.param.checkout.SessionCreateParams.builder()
                .setMode(com.stripe.param.checkout.SessionCreateParams.Mode.SUBSCRIPTION)
                // Só cartão (ADR-0047 §1.4). Na versão da API do SDK 34 o antigo payment_method_types virou este filtro.
                .addAllowedPaymentMethodType(
                        com.stripe.param.checkout.SessionCreateParams.AllowedPaymentMethodType.CARD)
                .setCustomer(customerId)
                .setClientReferenceId(workspace)
                .setSuccessUrl(request.urls().success())
                .setCancelUrl(request.urls().cancel())
                .putMetadata("workspaceId", workspace)
                .putMetadata("plan", request.plan().name())
                .addLineItem(com.stripe.param.checkout.SessionCreateParams.LineItem.builder()
                        .setPrice(prices.priceOf(request.plan()))
                        .setQuantity(1L)
                        .build())
                .setSubscriptionData(subscriptionData.build())
                .build();
        com.stripe.model.checkout.Session session = call("startCheckout", false,
                () -> client.v1().checkout().sessions().create(params, options(request.idempotencyKey())));
        log.debug("Stripe checkout session created sessionId={}", session.getId());
        if (session.getUrl() == null) {
            throw new BillingUnavailableException("checkout session without url");
        }
        Instant expires = session.getExpiresAt() == null ? clock.instant().plus(Duration.ofHours(24))
                : Instant.ofEpochSecond(session.getExpiresAt());
        return new CheckoutStarted(session.getId(), session.getUrl(), expires, customerId);
    }

    @Override
    public CheckoutResult checkoutResult(String sessionId) {
        com.stripe.model.checkout.Session session = call("checkoutResult", true,
                () -> client.v1().checkout().sessions().retrieve(sessionId));
        WorkspaceId workspace = workspaceId(session.getClientReferenceId());
        boolean completed = "complete".equals(session.getStatus()) && session.getSubscription() != null;
        return new CheckoutResult(workspace, completed ? fetch(session.getSubscription()) : null);
    }

    @Override
    public ProviderSubscription changePlan(String subscriptionRef, Plan plan, ChangeMode when,
                                           String idempotencyKey) {
        ensurePrices();
        Subscription subscription = retrieve(subscriptionRef);
        SubscriptionItem item = firstItem(subscription);
        String newPrice = prices.priceOf(plan);
        if ("trialing".equals(subscription.getStatus())) {
            // No trial não há período pago a preservar nem fatura: a troca vale já, nos dois sentidos, sem prorata e
            // sem cobrança (o preço novo vale a partir da primeira fatura, no fim do trial).
            releaseScheduleIfAny(subscription, idempotencyKey);
            SubscriptionUpdateParams params = SubscriptionUpdateParams.builder()
                    .addItem(SubscriptionUpdateParams.Item.builder().setId(item.getId()).setPrice(newPrice).build())
                    .setProrationBehavior(SubscriptionUpdateParams.ProrationBehavior.NONE)
                    .build();
            return snapshot(call("changePlan", true, () -> client.v1().subscriptions()
                    .update(subscriptionRef, params, options(idempotencyKey))));
        }
        if (when == ChangeMode.IMMEDIATE) {
            releaseScheduleIfAny(subscription, idempotencyKey);
            SubscriptionUpdateParams params = SubscriptionUpdateParams.builder()
                    .addItem(SubscriptionUpdateParams.Item.builder().setId(item.getId()).setPrice(newPrice).build())
                    .setProrationBehavior(SubscriptionUpdateParams.ProrationBehavior.ALWAYS_INVOICE)
                    // Só aplica o novo plano se a cobrança da diferença passar; senão fica pendente e o plano não muda.
                    .setPaymentBehavior(SubscriptionUpdateParams.PaymentBehavior.PENDING_IF_INCOMPLETE)
                    .build();
            Subscription updated = call("changePlan", true, () -> client.v1().subscriptions()
                    .update(subscriptionRef, params, options(idempotencyKey)));
            return snapshot(updated);
        }
        scheduleDowngrade(subscription, item, newPrice, idempotencyKey);
        return fetch(subscriptionRef);
    }

    @Override
    public ProviderSubscription cancelAtPeriodEnd(String subscriptionRef, String idempotencyKey) {
        Subscription subscription = retrieve(subscriptionRef);
        // Uma assinatura gerida por schedule não aceita mudança direta: solta o downgrade agendado antes de cancelar.
        releaseScheduleIfAny(subscription, idempotencyKey);
        return setCancelAtPeriodEnd(subscriptionRef, true, idempotencyKey);
    }

    @Override
    public ProviderSubscription resume(String subscriptionRef, String idempotencyKey) {
        return setCancelAtPeriodEnd(subscriptionRef, false, idempotencyKey);
    }

    @Override
    public String paymentMethodSession(String customerRef, String returnUrl) {
        SessionCreateParams params = SessionCreateParams.builder()
                .setCustomer(customerRef)
                .setReturnUrl(returnUrl)
                .setFlowData(SessionCreateParams.FlowData.builder()
                        .setType(SessionCreateParams.FlowData.Type.PAYMENT_METHOD_UPDATE)
                        .build())
                .build();
        Session session = call("paymentMethodSession", false,
                () -> client.v1().billingPortal().sessions().create(params));
        if (session.getUrl() == null) {
            throw new BillingUnavailableException("portal session without url");
        }
        return session.getUrl();
    }

    @Override
    public ProviderSubscription fetch(String subscriptionRef) {
        return snapshot(retrieve(subscriptionRef));
    }

    @Override
    public ProviderEvent verifyAndParse(byte[] rawBody, String signatureHeader) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new InvalidWebhookException(InvalidWebhookException.Reason.BAD_SIGNATURE);
        }
        String payload = new String(rawBody, StandardCharsets.UTF_8);
        Event event;
        try {
            event = Webhook.constructEvent(payload, signatureHeader, webhookSecret, webhookTolerance.getSeconds());
        } catch (SignatureVerificationException e) {
            throw new InvalidWebhookException(InvalidWebhookException.Reason.BAD_SIGNATURE);
        } catch (RuntimeException e) {
            throw new InvalidWebhookException(InvalidWebhookException.Reason.UNREADABLE);
        }
        if (event.getId() == null || event.getType() == null) {
            throw new InvalidWebhookException(InvalidWebhookException.Reason.UNREADABLE);
        }
        // Sem o campo, trata como produção: falha fechado.
        boolean livemode = !Boolean.FALSE.equals(event.getLivemode());
        return new ProviderEvent(event.getId(), event.getType(), objectRef(event.getType(), payload), livemode);
    }

    // --- mapeamento ----------------------------------------------------------------------------------------------

    /** A assinatura ou, no checkout, a sessão a que o evento se refere; nas faturas, a assinatura delas. */
    private String objectRef(String type, String payload) {
        JsonNode object;
        try {
            object = json.readTree(payload).path("data").path("object");
        } catch (RuntimeException e) {
            return null;
        }
        if (type.startsWith("invoice.")) {
            JsonNode ref = object.path("parent").path("subscription_details").path("subscription");
            if (!ref.isString()) {
                ref = object.path("subscription");
            }
            return ref.isString() ? ref.asString() : null;
        }
        JsonNode id = object.path("id");
        return id.isString() ? id.asString() : null;
    }

    private ProviderSubscription snapshot(Subscription subscription) {
        SubscriptionItem item = firstItem(subscription);
        Plan plan = prices.planOf(item.getPrice().getId())
                .orElseThrow(() -> new BillingUnavailableException("subscription with a price outside the catalog"));
        if (item.getCurrentPeriodStart() == null || item.getCurrentPeriodEnd() == null) {
            throw new BillingUnavailableException("subscription without a billing period");
        }
        return new ProviderSubscription(subscription.getId(), subscription.getCustomer(),
                workspaceId(metadata(subscription, "workspaceId")), plan,
                state(subscription.getStatus()), Instant.ofEpochSecond(item.getCurrentPeriodStart()),
                Instant.ofEpochSecond(item.getCurrentPeriodEnd()),
                Boolean.TRUE.equals(subscription.getCancelAtPeriodEnd()), scheduledPlan(subscription, plan),
                subscription.getTrialEnd() == null ? null : Instant.ofEpochSecond(subscription.getTrialEnd()),
                money(item));
    }

    /** O plano do downgrade agendado: a fase futura do schedule que a assinatura ainda tem, se o preço difere. */
    private Plan scheduledPlan(Subscription subscription, Plan current) {
        if (subscription.getSchedule() == null) {
            return null;
        }
        SubscriptionSchedule schedule = call("fetchSchedule", true,
                () -> client.v1().subscriptionSchedules().retrieve(subscription.getSchedule()));
        if (!"active".equals(schedule.getStatus()) || schedule.getPhases() == null) {
            return null;
        }
        long now = clock.instant().getEpochSecond();
        for (SubscriptionSchedule.Phase phase : schedule.getPhases()) {
            if (phase.getStartDate() != null && phase.getStartDate() > now && phase.getItems() != null
                    && !phase.getItems().isEmpty()) {
                Plan planOfPhase = prices.planOf(phase.getItems().get(0).getPrice()).orElse(null);
                if (planOfPhase != null && planOfPhase != current) {
                    return planOfPhase;
                }
            }
        }
        return null;
    }

    private static Money money(SubscriptionItem item) {
        Long amount = item.getPrice().getUnitAmount();
        if (amount == null || !BRL.getCurrencyCode().equalsIgnoreCase(item.getPrice().getCurrency())) {
            return null;
        }
        return new Money(BigDecimal.valueOf(amount, 2), BRL);
    }

    private static ProviderState state(String status) {
        if (status == null) {
            return ProviderState.PAUSED;
        }
        return switch (status) {
            case "trialing" -> ProviderState.TRIALING;
            case "active" -> ProviderState.ACTIVE;
            case "past_due" -> ProviderState.PAST_DUE;
            case "canceled" -> ProviderState.CANCELED;
            case "unpaid" -> ProviderState.UNPAID;
            case "incomplete" -> ProviderState.INCOMPLETE;
            case "incomplete_expired" -> ProviderState.INCOMPLETE_EXPIRED;
            // "paused" e qualquer valor novo: o app não muda nada até saber o que significa.
            default -> ProviderState.PAUSED;
        };
    }

    private static String metadata(Subscription subscription, String key) {
        return subscription.getMetadata() == null ? null : subscription.getMetadata().get(key);
    }

    private static WorkspaceId workspaceId(String value) {
        try {
            return value == null ? null : new WorkspaceId(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static SubscriptionItem firstItem(Subscription subscription) {
        if (subscription.getItems() == null || subscription.getItems().getData() == null
                || subscription.getItems().getData().isEmpty()) {
            throw new BillingUnavailableException("subscription without items");
        }
        return subscription.getItems().getData().get(0);
    }

    // --- chamadas ------------------------------------------------------------------------------------------------

    private Subscription retrieve(String subscriptionRef) {
        return call("fetch", true, () -> client.v1().subscriptions().retrieve(subscriptionRef));
    }

    private ProviderSubscription setCancelAtPeriodEnd(String subscriptionRef, boolean cancel, String idempotencyKey) {
        SubscriptionUpdateParams params = SubscriptionUpdateParams.builder().setCancelAtPeriodEnd(cancel).build();
        Subscription updated = call(cancel ? "cancelAtPeriodEnd" : "resume", true,
                () -> client.v1().subscriptions().update(subscriptionRef, params, options(idempotencyKey)));
        return snapshot(updated);
    }

    private void releaseScheduleIfAny(Subscription subscription, String idempotencyKey) {
        if (subscription.getSchedule() == null) {
            return;
        }
        call("releaseSchedule", true, () -> client.v1().subscriptionSchedules().release(subscription.getSchedule(),
                options(idempotencyKey == null ? null : idempotencyKey + ":release")));
    }

    /** Downgrade no fim do ciclo: um schedule a partir da assinatura, com a fase atual e uma segunda no preço novo. */
    private void scheduleDowngrade(Subscription subscription, SubscriptionItem item, String newPrice,
                                   String idempotencyKey) {
        SubscriptionSchedule schedule;
        if (subscription.getSchedule() != null) {
            schedule = call("scheduleDowngrade", true,
                    () -> client.v1().subscriptionSchedules().retrieve(subscription.getSchedule()));
        } else {
            SubscriptionScheduleCreateParams create = SubscriptionScheduleCreateParams.builder()
                    .setFromSubscription(subscription.getId()).build();
            schedule = call("scheduleDowngrade", true, () -> client.v1().subscriptionSchedules()
                    .create(create, options(idempotencyKey == null ? null : idempotencyKey + ":schedule")));
        }
        SubscriptionSchedule.Phase current = currentPhase(schedule);
        SubscriptionScheduleUpdateParams update = SubscriptionScheduleUpdateParams.builder()
                .setEndBehavior(SubscriptionScheduleUpdateParams.EndBehavior.RELEASE)
                .setProrationBehavior(SubscriptionScheduleUpdateParams.ProrationBehavior.NONE)
                .addPhase(SubscriptionScheduleUpdateParams.Phase.builder()
                        .setStartDate(current.getStartDate())
                        .setEndDate(current.getEndDate())
                        .addItem(SubscriptionScheduleUpdateParams.Phase.Item.builder()
                                .setPrice(item.getPrice().getId()).setQuantity(1L).build())
                        .build())
                .addPhase(SubscriptionScheduleUpdateParams.Phase.builder()
                        .setDuration(SubscriptionScheduleUpdateParams.Phase.Duration.builder()
                                .setInterval(SubscriptionScheduleUpdateParams.Phase.Duration.Interval.MONTH)
                                .setIntervalCount(1L).build())
                        .addItem(SubscriptionScheduleUpdateParams.Phase.Item.builder()
                                .setPrice(newPrice).setQuantity(1L).build())
                        .build())
                .build();
        call("scheduleDowngrade", true, () -> client.v1().subscriptionSchedules()
                .update(schedule.getId(), update, options(idempotencyKey)));
    }

    private static SubscriptionSchedule.Phase currentPhase(SubscriptionSchedule schedule) {
        List<SubscriptionSchedule.Phase> phases = schedule.getPhases();
        if (phases == null || phases.isEmpty() || phases.get(0).getStartDate() == null
                || phases.get(0).getEndDate() == null) {
            throw new BillingUnavailableException("schedule without a current phase");
        }
        return phases.get(0);
    }

    // --- Prices e erros ------------------------------------------------------------------------------------------

    /** Os Prices conferem com o catálogo, ou a operação de cobrança falha fechada (ADR-0047 §4.2). */
    private synchronized void ensurePrices() {
        if (pricesValid) {
            return;
        }
        Instant now = clock.instant();
        if (lastPriceCheck != null && now.isBefore(lastPriceCheck.plus(PRICE_RECHECK))) {
            throw new BillingUnavailableException("prices not validated");
        }
        lastPriceCheck = now;
        boolean valid;
        try {
            valid = prices.matchesCatalog(client, catalog);
        } catch (StripeException e) {
            metrics.providerFailure("validatePrices");
            log.warn("Stripe prices could not be checked status={} code={}", e.getStatusCode(), e.getCode());
            throw new BillingUnavailableException("prices could not be checked");
        }
        if (!valid) {
            metrics.priceMismatch();
            throw new BillingUnavailableException("prices do not match the catalog");
        }
        pricesValid = true;
    }

    private static RequestOptions options(String idempotencyKey) {
        return idempotencyKey == null ? RequestOptions.getDefault()
                : RequestOptions.builder().setIdempotencyKey(idempotencyKey).build();
    }

    @FunctionalInterface
    private interface StripeCall<T> {
        T run() throws StripeException;
    }

    /**
     * @param missingIsNotFound 404 da Stripe vira "objeto inexistente"; nas demais operações (um recurso nosso que
     *                          sumiu) é falha do provedor
     */
    private <T> T call(String operation, boolean missingIsNotFound, StripeCall<T> call) {
        try {
            return call.run();
        } catch (StripeException e) {
            if (missingIsNotFound && Integer.valueOf(404).equals(e.getStatusCode())) {
                throw new ProviderObjectNotFoundException();
            }
            metrics.providerFailure(operation);
            // Só status e código: a mensagem da Stripe pode trazer ids e valores.
            log.warn("Stripe call failed operation={} status={} code={}", operation, e.getStatusCode(), e.getCode());
            throw new BillingUnavailableException(operation + " failed");
        }
    }
}
