package com.smarthealthfinance.monetization.infrastructure.persistence.adapter;

import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.domain.enums.WebhookEventStatus;
import com.smarthealthfinance.monetization.domain.model.BillingWebhookEvent;
import com.smarthealthfinance.monetization.domain.repository.BillingWebhookEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Webhooks gravados sem payload (ADR-0047 §6.3), em SQL puro: o lock e o ON CONFLICT são o ponto. */
@Repository
public class JdbcBillingWebhookEvents implements BillingWebhookEvents {

    private static final Logger log = LoggerFactory.getLogger(JdbcBillingWebhookEvents.class);

    private final JdbcTemplate jdbc;

    public JdbcBillingWebhookEvents(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean addIfAbsent(BillingWebhookEvent event) {
        return jdbc.update("""
                insert into billing_webhook_events (id, provider, event_id, event_type, object_ref, livemode,
                                                    received_at, status, attempts, next_attempt_at, last_error_code,
                                                    processed_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                on conflict (provider, event_id) do nothing
                """, event.id(), event.provider().name(), event.eventId(), event.eventType(), event.objectRef(),
                event.livemode(), Timestamp.from(event.receivedAt()), event.status().name(), event.attempts(),
                Timestamp.from(event.nextAttemptAt()), event.lastErrorCode(), timestamp(event.processedAt())) == 1;
    }

    @Override
    public List<BillingWebhookEvent> lockDue(BillingProviderCode provider, Instant now, int limit) {
        return jdbc.query("""
                select id, provider, event_id, event_type, object_ref, livemode, received_at, status, attempts,
                       next_attempt_at, last_error_code, processed_at
                from billing_webhook_events
                where status = 'PENDING' and provider = ? and next_attempt_at <= ?
                order by next_attempt_at, id
                limit ?
                for update skip locked
                """, (rs, row) -> BillingWebhookEvent.restore(rs.getObject("id", UUID.class),
                BillingProviderCode.valueOf(rs.getString("provider")), rs.getString("event_id"),
                rs.getString("event_type"), rs.getString("object_ref"), rs.getBoolean("livemode"),
                rs.getTimestamp("received_at").toInstant(), WebhookEventStatus.valueOf(rs.getString("status")),
                rs.getInt("attempts"), rs.getTimestamp("next_attempt_at").toInstant(),
                rs.getString("last_error_code"), instant(rs.getTimestamp("processed_at"))),
                provider.name(), Timestamp.from(now), limit);
    }

    @Override
    public void save(BillingWebhookEvent event) {
        // Só atualiza um evento ainda PENDING: quem terminou depois de a reserva vencer (e de outro já ter concluído o
        // evento) nunca sobrescreve um PROCESSED, IGNORED ou FAILED.
        int updated = jdbc.update("""
                update billing_webhook_events
                set status = ?, attempts = ?, next_attempt_at = ?, last_error_code = ?, processed_at = ?
                where id = ? and status = 'PENDING'
                """, event.status().name(), event.attempts(), Timestamp.from(event.nextAttemptAt()),
                event.lastErrorCode(), timestamp(event.processedAt()), event.id());
        if (updated == 0) {
            log.debug("Billing webhook save skipped: the event is no longer pending id={}", event.id());
        }
    }

    @Override
    public int deleteProcessedBefore(Instant cutoff) {
        return jdbc.update("""
                delete from billing_webhook_events
                where status in ('PROCESSED', 'IGNORED') and processed_at < ?
                """, Timestamp.from(cutoff));
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
