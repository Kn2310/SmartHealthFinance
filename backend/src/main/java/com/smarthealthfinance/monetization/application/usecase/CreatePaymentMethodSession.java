package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.exception.SubscriptionNotActiveException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.service.BillingReturnUrls;
import com.smarthealthfinance.monetization.application.service.SubscriptionAccess;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.BillingCustomers;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Trocar o cartão (ADR-0047 §5.6): a URL da página hospedada do provedor, com volta para a tela de cobrança. Nada de
 * cartão passa pelo app. Só quem já tem cliente no provedor (já passou por um checkout) tem o que trocar.
 */
@Service
public class CreatePaymentMethodSession {

    private final SubscriptionAccess access;
    private final SubscriptionRepository subscriptions;
    private final BillingCustomers customers;
    private final BillingProvider provider;
    private final BillingReturnUrls returnUrls;

    public CreatePaymentMethodSession(SubscriptionAccess access, SubscriptionRepository subscriptions,
                                      BillingCustomers customers, BillingProvider provider,
                                      BillingReturnUrls returnUrls) {
        this.access = access;
        this.subscriptions = subscriptions;
        this.customers = customers;
        this.provider = provider;
        this.returnUrls = returnUrls;
    }

    /**
     * @return a URL da página hospedada
     * @throws SubscriptionNotActiveException o Workspace nunca assinou
     */
    public String execute(UUID workspaceId) {
        SubscriptionAccess.Member member = access.requireMember(workspaceId);
        // O cliente da própria assinatura vale mais que o da tabela de clientes (é o que o provedor de fato cobra).
        String customerRef = subscriptions.findCurrent(member.workspaceId())
                .filter(subscription -> subscription.provider().filter(provider.code()::equals).isPresent())
                .flatMap(Subscription::providerCustomerId)
                .or(() -> customers.find(member.workspaceId(), provider.code()))
                .orElseThrow(SubscriptionNotActiveException::new);
        return provider.paymentMethodSession(customerRef, returnUrls.portal());
    }
}
