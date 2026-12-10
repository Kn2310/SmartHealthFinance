package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.monetization.application.exception.ProviderObjectNotFoundException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingProvider.CheckoutResult;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ProviderSubscription;
import com.smarthealthfinance.monetization.domain.model.BillingWebhookEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.Set;

/**
 * Trata um evento gravado (ADR-0047 §6.4, §6.5): busca o estado atual no provedor e o aplica, de modo que a ordem e a
 * duplicidade dos eventos não importam. Numa transação própria, para que a falha de um evento não desfaça os outros do
 * lote nem o lock do job.
 */
@Service
public class BillingWebhookHandler {

    private static final Logger log = LoggerFactory.getLogger(BillingWebhookHandler.class);

    public static final String CHECKOUT_COMPLETED = "checkout.session.completed";
    public static final String TRIAL_WILL_END = "customer.subscription.trial_will_end";

    /** Tipos cujo objeto é a assinatura (ou a fatura dela): o snapshot vem de um {@code fetch}. */
    private static final Set<String> SUBSCRIPTION_TYPES = Set.of("customer.subscription.created",
            "customer.subscription.updated", "customer.subscription.deleted", "invoice.paid",
            "invoice.payment_failed");

    /** O que o tratamento concluiu: aplicado, ou ignorado com o motivo. */
    public record Outcome(boolean applied, String ignoredCode) {

        public static Outcome processed() {
            return new Outcome(true, null);
        }

        public static Outcome ignored(String code) {
            return new Outcome(false, code);
        }
    }

    private final BillingProvider provider;
    private final SubscriptionSync sync;

    public BillingWebhookHandler(BillingProvider provider, SubscriptionSync sync) {
        this.provider = provider;
        this.sync = sync;
    }

    /**
     * @throws com.smarthealthfinance.monetization.application.exception.BillingUnavailableException provedor fora:
     *         transitória, o job tenta de novo
     * @throws com.smarthealthfinance.monetization.application.exception.BillingSyncException conflito que repetir não
     *         resolve
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Outcome handle(BillingWebhookEvent event) {
        String type = event.eventType();
        if (TRIAL_WILL_END.equals(type)) {
            // Só registrado (ADR-0047 §6.5): o aviso ao usuário é da Parte D.
            return Outcome.processed();
        }
        if (CHECKOUT_COMPLETED.equals(type)) {
            return checkoutCompleted(event);
        }
        if (SUBSCRIPTION_TYPES.contains(type)) {
            return subscriptionChanged(event);
        }
        return Outcome.ignored("UNHANDLED_TYPE");
    }

    private Outcome checkoutCompleted(BillingWebhookEvent event) {
        if (event.objectRef() == null) {
            return Outcome.ignored("NO_OBJECT");
        }
        CheckoutResult result;
        try {
            result = provider.checkoutResult(event.objectRef());
        } catch (ProviderObjectNotFoundException e) {
            return Outcome.ignored("PROVIDER_OBJECT_NOT_FOUND");
        }
        if (result.workspaceId() == null) {
            return Outcome.ignored("NO_WORKSPACE");
        }
        if (result.subscription() == null) {
            return Outcome.processed();
        }
        Optional<SubscriptionSync.Applied> applied = sync.applyCheckout(result.workspaceId(), null,
                result.subscription(), event.eventId());
        log.debug("Checkout webhook applied eventId={} created={}", event.eventId(), applied.isPresent());
        return Outcome.processed();
    }

    private Outcome subscriptionChanged(BillingWebhookEvent event) {
        if (event.objectRef() == null) {
            return Outcome.ignored("NO_OBJECT");
        }
        ProviderSubscription snapshot;
        try {
            snapshot = provider.fetch(event.objectRef());
        } catch (ProviderObjectNotFoundException e) {
            return Outcome.ignored("PROVIDER_OBJECT_NOT_FOUND");
        }
        return sync.apply(snapshot, null, event.eventId(), null, null).isPresent()
                ? Outcome.processed() : Outcome.ignored("UNKNOWN_SUBSCRIPTION");
    }
}
