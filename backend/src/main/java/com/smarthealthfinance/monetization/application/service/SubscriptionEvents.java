package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionCause;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.shared.application.event.IntegrationEvent;
import com.smarthealthfinance.shared.application.port.EventOutbox;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Eventos {@code subscription.changed} e {@code entitlements.changed} v1 (ADR-0046 §6), na outbox e na mesma transação.
 * Payload só com ids e códigos; sem consumidor no MVP. {@code previousStatus} some do payload na criação.
 */
@Service
public class SubscriptionEvents {

    public static final String SUBSCRIPTION_CHANGED = "subscription.changed";
    public static final String ENTITLEMENTS_CHANGED = "entitlements.changed";
    public static final int VERSION = 1;

    private static final String AGGREGATE = "Subscription";

    private final EventOutbox outbox;

    public SubscriptionEvents(EventOutbox outbox) {
        this.outbox = outbox;
    }

    /** @param previousStatus nulo quando a assinatura acaba de nascer */
    public void subscriptionChanged(Subscription subscription, SubscriptionStatus previousStatus,
                                    SubscriptionCause cause) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("subscriptionId", subscription.id().value().toString());
        payload.put("plan", subscription.plan().name());
        payload.put("status", subscription.status().name());
        if (previousStatus != null) {
            payload.put("previousStatus", previousStatus.name());
        }
        payload.put("cause", cause.name());
        payload.put("catalogVersion", subscription.catalogVersion());
        outbox.append(new IntegrationEvent(SUBSCRIPTION_CHANGED, VERSION, subscription.workspaceId().value(),
                AGGREGATE, subscription.id().value(), null, payload));
    }

    /** O plano efetivo mudou (início e fim do trial, expiração); {@code effectivePlan} é o de depois da mudança. */
    public void entitlementsChanged(Subscription subscription, Plan effectivePlan, Instant effectiveAt) {
        outbox.append(new IntegrationEvent(ENTITLEMENTS_CHANGED, VERSION, subscription.workspaceId().value(),
                AGGREGATE, subscription.id().value(), null, Map.of(
                        "plan", effectivePlan.name(),
                        "catalogVersion", subscription.catalogVersion(),
                        "effectiveAt", effectiveAt.toString())));
    }
}
