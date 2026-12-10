package com.smarthealthfinance.monetization.domain.model;

import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.WebhookEventStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Um webhook do provedor gravado para ser processado depois (ADR-0047 §6.3). Não guarda o corpo: o estado atual vem de
 * um {@code fetch} no provedor, então a ordem e a duplicidade dos eventos não importam. Falha transitória tenta de novo
 * com backoff até o limite de tentativas; depois vira {@code FAILED}. O tempo vem de fora.
 */
public class BillingWebhookEvent {

    /** Espera depois da primeira falha; dobra a cada tentativa até {@link #MAX_BACKOFF}. */
    public static final Duration BASE_BACKOFF = Duration.ofSeconds(10);
    public static final Duration MAX_BACKOFF = Duration.ofMinutes(15);

    private final UUID id;
    private final BillingProviderCode provider;
    private final String eventId;
    private final String eventType;
    private final String objectRef;
    private final boolean livemode;
    private final Instant receivedAt;
    private WebhookEventStatus status;
    private int attempts;
    private Instant nextAttemptAt;
    private String lastErrorCode;
    private Instant processedAt;

    private BillingWebhookEvent(UUID id, BillingProviderCode provider, String eventId, String eventType,
                                String objectRef, boolean livemode, Instant receivedAt, WebhookEventStatus status,
                                int attempts, Instant nextAttemptAt, String lastErrorCode, Instant processedAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.provider = Objects.requireNonNull(provider, "provider");
        this.eventId = Objects.requireNonNull(eventId, "eventId");
        this.eventType = Objects.requireNonNull(eventType, "eventType");
        this.objectRef = objectRef;
        this.livemode = livemode;
        this.receivedAt = Objects.requireNonNull(receivedAt, "receivedAt");
        this.status = Objects.requireNonNull(status, "status");
        this.attempts = attempts;
        this.nextAttemptAt = Objects.requireNonNull(nextAttemptAt, "nextAttemptAt");
        this.lastErrorCode = lastErrorCode;
        this.processedAt = processedAt;
    }

    public static BillingWebhookEvent received(UUID id, BillingProviderCode provider, String eventId,
                                               String eventType, String objectRef, boolean livemode, Instant now) {
        return new BillingWebhookEvent(id, provider, eventId, eventType, objectRef, livemode, now,
                WebhookEventStatus.PENDING, 0, now, null, null);
    }

    public static BillingWebhookEvent restore(UUID id, BillingProviderCode provider, String eventId,
                                              String eventType, String objectRef, boolean livemode,
                                              Instant receivedAt, WebhookEventStatus status, int attempts,
                                              Instant nextAttemptAt, String lastErrorCode, Instant processedAt) {
        return new BillingWebhookEvent(id, provider, eventId, eventType, objectRef, livemode, receivedAt, status,
                attempts, nextAttemptAt, lastErrorCode, processedAt);
    }

    /**
     * Reserva o evento para quem o pegou e conta a tentativa: até {@code until} ninguém mais o vê como devido. Se o
     * processamento morrer no meio (inclusive a JVM), o evento volta à fila quando a reserva vence com a tentativa já
     * contada, então um evento que sempre mata o processo chega ao limite e vira FAILED. Os demais métodos não contam de
     * novo.
     */
    public void lease(Instant until) {
        requirePending();
        attempts++;
        nextAttemptAt = until;
    }

    public void markProcessed(Instant now) {
        requirePending();
        status = WebhookEventStatus.PROCESSED;
        lastErrorCode = null;
        processedAt = now;
    }

    /** Tipo fora da lista ou objeto que não é nosso. O código diz por que, sem mensagem do provedor. */
    public void markIgnored(String code, Instant now) {
        requirePending();
        status = WebhookEventStatus.IGNORED;
        lastErrorCode = code;
        processedAt = now;
    }

    /** Falha que repetir não resolve: vai direto a FAILED. */
    public void markFailed(String code, Instant now) {
        requirePending();
        status = WebhookEventStatus.FAILED;
        lastErrorCode = code;
        processedAt = now;
    }

    /**
     * Falha transitória: volta à fila com backoff, ou vira FAILED ao esgotar as tentativas.
     *
     * @return true se esgotou e virou FAILED
     */
    public boolean retryLater(String code, Instant now, int maxAttempts) {
        requirePending();
        lastErrorCode = code;
        if (attempts >= maxAttempts) {
            status = WebhookEventStatus.FAILED;
            processedAt = now;
            return true;
        }
        nextAttemptAt = now.plus(backoff(attempts));
        return false;
    }

    /** Espera depois da {@code attempt}-ésima falha: 10 s, 20 s, 40 s... limitada a 15 min. */
    public static Duration backoff(int attempt) {
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt starts at 1");
        }
        long factor = 1L << Math.min(attempt - 1, 20);
        Duration wait = BASE_BACKOFF.multipliedBy(factor);
        return wait.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : wait;
    }

    private void requirePending() {
        if (status != WebhookEventStatus.PENDING) {
            throw new IllegalStateException("webhook event is not pending");
        }
    }

    public UUID id() { return id; }
    public BillingProviderCode provider() { return provider; }
    public String eventId() { return eventId; }
    public String eventType() { return eventType; }
    public String objectRef() { return objectRef; }
    public boolean livemode() { return livemode; }
    public Instant receivedAt() { return receivedAt; }
    public WebhookEventStatus status() { return status; }
    public int attempts() { return attempts; }
    public Instant nextAttemptAt() { return nextAttemptAt; }
    public String lastErrorCode() { return lastErrorCode; }
    public Instant processedAt() { return processedAt; }
}
