package com.smarthealthfinance.monetization.infrastructure.billing.simulated;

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
import com.smarthealthfinance.monetization.infrastructure.billing.WebhookSignature;
import com.smarthealthfinance.shared.domain.Money;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Provedor simulado (ADR-0047 §2): em memória e determinístico, o padrão de CI, testes, E2E e local sem chaves. Simula
 * sessão de checkout (paga ou não), assinatura, upgrade, downgrade agendado, cancelamento, retomada, falha de cobrança,
 * recuperação, fim de período e indisponibilidade, e assina eventos do mesmo jeito que a Stripe (HMAC-SHA256 do
 * {@code Stripe-Signature}), com um segredo que só ele conhece (aleatório a cada subida, se não configurado). Sem rede e
 * sem nenhuma chave. Os métodos de simulação ({@code pay...}, {@code fail...}, {@code signedEvent}) são os controles que
 * os testes usam no lugar do mundo real.
 */
public class SimulatedBillingProvider implements BillingProvider {

    private static final Currency BRL = Currency.getInstance("BRL");
    private static final Duration CYCLE = Duration.ofDays(30);
    private static final Duration SESSION_TTL = Duration.ofHours(24);
    private static final Duration SIGNATURE_TOLERANCE = Duration.ofMinutes(5);

    /** O corpo e o cabeçalho de um evento assinado, prontos para o POST no webhook. */
    public record SignedEvent(String eventId, byte[] body, String signature) {
    }

    private static final class Session {
        String id;
        WorkspaceId workspaceId;
        Plan plan;
        String customerRef;
        Instant trialEnd;
        boolean paid;
        String subscriptionRef;
    }

    private static final class Sub {
        String ref;
        String customerRef;
        WorkspaceId workspaceId;
        Plan plan;
        ProviderState state;
        Instant periodStart;
        Instant periodEnd;
        boolean cancelAtPeriodEnd;
        Plan scheduledPlan;
        Instant trialEnd;
    }

    private final PlanCatalog catalog;
    private final Clock clock;
    private final JsonMapper json;
    private final BillingMetrics metrics;
    private final String webhookSecret;
    private final boolean autoPay;

    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final Map<String, Sub> subscriptions = new LinkedHashMap<>();
    private volatile boolean unavailable;
    private final AtomicLong sequence = new AtomicLong();

    public SimulatedBillingProvider(PlanCatalog catalog, Clock clock, JsonMapper json, BillingMetrics metrics,
                                    String webhookSecret, boolean autoPay) {
        this.catalog = catalog;
        this.clock = clock;
        this.json = json;
        this.metrics = metrics;
        this.webhookSecret = webhookSecret == null || webhookSecret.isBlank() ? randomSecret() : webhookSecret;
        this.autoPay = autoPay;
    }

    @Override
    public BillingProviderCode code() {
        return BillingProviderCode.SIMULATED;
    }

    // --- porta ---------------------------------------------------------------------------------------------------

    @Override
    public synchronized String createCustomer(WorkspaceId workspaceId, String payerEmail) {
        requireAvailable("createCustomer");
        return "cus_sim_" + nextId();
    }

    @Override
    public synchronized CheckoutStarted startCheckout(CheckoutRequest request) {
        requireAvailable("startCheckout");
        Session session = new Session();
        session.id = "cs_sim_" + nextId();
        session.workspaceId = request.workspaceId();
        session.plan = request.plan();
        session.customerRef = request.customerRef();
        session.trialEnd = request.trialEnd();
        sessions.put(session.id, session);
        if (autoPay) {
            payCheckout(session.id);
        }
        return new CheckoutStarted(session.id, "https://billing.simulated.invalid/checkout/" + session.id,
                clock.instant().plus(SESSION_TTL), session.customerRef);
    }

    @Override
    public synchronized CheckoutResult checkoutResult(String sessionId) {
        requireAvailable("checkoutResult");
        Session session = sessions.get(sessionId);
        if (session == null) {
            throw new ProviderObjectNotFoundException();
        }
        return new CheckoutResult(session.workspaceId,
                session.paid ? snapshot(subscriptions.get(session.subscriptionRef)) : null);
    }

    @Override
    public synchronized ProviderSubscription changePlan(String subscriptionRef, Plan plan, ChangeMode when,
                                                        String idempotencyKey) {
        requireAvailable("changePlan");
        Sub sub = require(subscriptionRef);
        // No trial não há período pago a preservar nem cobrança: a troca vale já, nos dois sentidos.
        if (when == ChangeMode.IMMEDIATE || sub.state == ProviderState.TRIALING) {
            sub.plan = plan;
            sub.scheduledPlan = null;
        } else {
            sub.scheduledPlan = plan;
        }
        return snapshot(sub);
    }

    @Override
    public synchronized ProviderSubscription cancelAtPeriodEnd(String subscriptionRef, String idempotencyKey) {
        requireAvailable("cancelAtPeriodEnd");
        Sub sub = require(subscriptionRef);
        sub.cancelAtPeriodEnd = true;
        sub.scheduledPlan = null;
        return snapshot(sub);
    }

    @Override
    public synchronized ProviderSubscription resume(String subscriptionRef, String idempotencyKey) {
        requireAvailable("resume");
        Sub sub = require(subscriptionRef);
        sub.cancelAtPeriodEnd = false;
        return snapshot(sub);
    }

    @Override
    public String paymentMethodSession(String customerRef, String returnUrl) {
        requireAvailable("paymentMethodSession");
        return "https://billing.simulated.invalid/portal/" + customerRef;
    }

    @Override
    public synchronized ProviderSubscription fetch(String subscriptionRef) {
        requireAvailable("fetch");
        return snapshot(require(subscriptionRef));
    }

    @Override
    public ProviderEvent verifyAndParse(byte[] rawBody, String signatureHeader) {
        if (!WebhookSignature.verify(signatureHeader, rawBody, webhookSecret, clock.instant(), SIGNATURE_TOLERANCE)) {
            throw new InvalidWebhookException(InvalidWebhookException.Reason.BAD_SIGNATURE);
        }
        try {
            JsonNode root = json.readTree(new String(rawBody, StandardCharsets.UTF_8));
            String id = root.path("id").asString("");
            String type = root.path("type").asString("");
            if (id.isBlank() || type.isBlank()) {
                throw new InvalidWebhookException(InvalidWebhookException.Reason.UNREADABLE);
            }
            JsonNode ref = root.path("data").path("object").path("id");
            return new ProviderEvent(id, type, ref.isString() ? ref.asString() : null, root.path("livemode").asBoolean());
        } catch (InvalidWebhookException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new InvalidWebhookException(InvalidWebhookException.Reason.UNREADABLE);
        }
    }

    // --- controles de simulação (usados pelos testes) -----------------------------------------------------------

    /** O cliente pagou a sessão: nasce a assinatura (TRIALING se havia trial, senão ACTIVE) com o ciclo de 30 dias. */
    public synchronized String payCheckout(String sessionId) {
        Session session = sessions.get(sessionId);
        if (session == null) {
            throw new ProviderObjectNotFoundException();
        }
        if (session.paid) {
            return session.subscriptionRef;
        }
        Instant now = clock.instant();
        Sub sub = new Sub();
        sub.ref = "sub_sim_" + nextId();
        sub.customerRef = session.customerRef;
        sub.workspaceId = session.workspaceId;
        sub.plan = session.plan;
        sub.periodStart = now;
        if (session.trialEnd != null) {
            sub.state = ProviderState.TRIALING;
            sub.trialEnd = session.trialEnd;
            sub.periodEnd = session.trialEnd;
        } else {
            sub.state = ProviderState.ACTIVE;
            sub.periodEnd = now.plus(CYCLE);
        }
        subscriptions.put(sub.ref, sub);
        session.paid = true;
        session.subscriptionRef = sub.ref;
        return sub.ref;
    }

    /** O fim do trial: a primeira fatura foi paga e a assinatura vira ACTIVE com o primeiro ciclo. */
    public synchronized void firstInvoicePaid(String subscriptionRef) {
        Sub sub = require(subscriptionRef);
        sub.state = ProviderState.ACTIVE;
        sub.periodStart = clock.instant();
        sub.periodEnd = sub.periodStart.plus(CYCLE);
        sub.trialEnd = null;
    }

    /** A renovação foi cobrada: novo ciclo, e o downgrade agendado entra em vigor. */
    public synchronized void renew(String subscriptionRef) {
        Sub sub = require(subscriptionRef);
        sub.state = ProviderState.ACTIVE;
        sub.periodStart = sub.periodEnd;
        sub.periodEnd = sub.periodStart.plus(CYCLE);
        if (sub.scheduledPlan != null) {
            sub.plan = sub.scheduledPlan;
            sub.scheduledPlan = null;
        }
    }

    /** A cobrança falhou: o provedor passa a PAST_DUE. */
    public synchronized void failPayment(String subscriptionRef) {
        require(subscriptionRef).state = ProviderState.PAST_DUE;
    }

    /** Uma nova tentativa foi paga: volta a ACTIVE com o ciclo seguinte. */
    public synchronized void recoverPayment(String subscriptionRef) {
        renew(subscriptionRef);
    }

    /** O provedor encerrou a assinatura (fim do ciclo cancelado, ou tentativas esgotadas): estado CANCELED. */
    public synchronized void endSubscription(String subscriptionRef) {
        require(subscriptionRef).state = ProviderState.CANCELED;
    }

    /** Força o estado do provedor (teste de um estado que o ciclo de vida local não aceita). */
    public synchronized void forceState(String subscriptionRef, ProviderState state) {
        require(subscriptionRef).state = state;
    }

    /** O provedor deixa de responder: toda chamada falha como 503 {@code BILLING_UNAVAILABLE}. */
    public void setUnavailable(boolean value) {
        this.unavailable = value;
    }

    /** Esquece sessões, assinaturas e o modo indisponível (os testes compartilham o contexto). */
    public synchronized void reset() {
        sessions.clear();
        subscriptions.clear();
        unavailable = false;
    }

    /** A referência da assinatura mais recente deste Workspace, para o teste agir nela. */
    public synchronized String latestSubscriptionRef(WorkspaceId workspaceId) {
        String found = null;
        for (Sub sub : subscriptions.values()) {
            if (sub.workspaceId.equals(workspaceId)) {
                found = sub.ref;
            }
        }
        return found;
    }

    public synchronized ProviderSubscription current(String subscriptionRef) {
        return snapshot(require(subscriptionRef));
    }

    /** Altera o objeto do provedor para outro Workspace, como se o {@code metadata} estivesse trocado (teste de isolamento). */
    public synchronized void reassignCustomer(String subscriptionRef, String customerRef) {
        require(subscriptionRef).customerRef = customerRef;
    }

    public synchronized void reassignWorkspace(String subscriptionRef, WorkspaceId workspaceId) {
        require(subscriptionRef).workspaceId = workspaceId;
    }

    public SignedEvent signedEvent(String type, String objectRef) {
        return signedEvent("evt_sim_" + nextId(), type, objectRef, false, clock.instant());
    }

    public SignedEvent signedEvent(String eventId, String type, String objectRef, boolean livemode,
                                   Instant timestamp) {
        String body = "{\"id\":\"" + eventId + "\",\"object\":\"event\",\"type\":\"" + type + "\",\"livemode\":"
                + livemode + ",\"data\":{\"object\":{\"id\":" + (objectRef == null ? "null" : "\"" + objectRef + "\"")
                + "}}}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return new SignedEvent(eventId, bytes, WebhookSignature.sign(webhookSecret, timestamp, bytes));
    }

    // --- internos ------------------------------------------------------------------------------------------------

    private void requireAvailable(String operation) {
        if (unavailable) {
            metrics.providerFailure(operation);
            throw new BillingUnavailableException("simulated outage");
        }
    }

    private Sub require(String ref) {
        Sub sub = subscriptions.get(ref);
        if (sub == null) {
            throw new ProviderObjectNotFoundException();
        }
        return sub;
    }

    private ProviderSubscription snapshot(Sub sub) {
        return new ProviderSubscription(sub.ref, sub.customerRef, sub.workspaceId, sub.plan,
                sub.state, sub.periodStart, sub.periodEnd, sub.cancelAtPeriodEnd, sub.scheduledPlan, sub.trialEnd,
                new Money(catalog.spec(sub.plan).price(), BRL));
    }

    private String nextId() {
        return UUID.nameUUIDFromBytes(("sim-" + sequence.incrementAndGet() + "-" + hashCode()).getBytes(StandardCharsets.UTF_8))
                .toString().replace("-", "").substring(0, 20);
    }

    private static String randomSecret() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
