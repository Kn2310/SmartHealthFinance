package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.exception.SubscriptionActiveException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingProvider.CheckoutRequest;
import com.smarthealthfinance.monetization.application.port.BillingProvider.CheckoutStarted;
import com.smarthealthfinance.monetization.application.port.BillingSettings;
import com.smarthealthfinance.monetization.application.service.BillingReturnUrls;
import com.smarthealthfinance.monetization.application.service.SubscriptionAccess;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionOrigin;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.BillingCustomers;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.domain.valueobject.BillingIdempotencyKey;
import com.smarthealthfinance.shared.domain.InvalidValueException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Assinar (ADR-0047 §5.1, §5.2): cria a sessão de checkout hospedado e devolve a URL. Free, ou trial opt-in em curso (a
 * primeira cobrança cai no fim do trial); com uma assinatura paga vigente, 409. Nada é gravado na assinatura: ela só
 * nasce quando o checkout é confirmado ou o webhook chega. Sem transação aberta durante a chamada ao provedor.
 */
@Service
public class StartCheckout {

    private static final Logger log = LoggerFactory.getLogger(StartCheckout.class);

    public record Result(String url, Instant expiresAt) {
    }

    private final SubscriptionAccess access;
    private final SubscriptionRepository subscriptions;
    private final BillingCustomers customers;
    private final BillingProvider provider;
    private final BillingReturnUrls returnUrls;
    private final BillingSettings settings;
    private final Clock clock;

    public StartCheckout(SubscriptionAccess access, SubscriptionRepository subscriptions, BillingCustomers customers,
                         BillingProvider provider, BillingReturnUrls returnUrls, BillingSettings settings,
                         Clock clock) {
        this.access = access;
        this.subscriptions = subscriptions;
        this.customers = customers;
        this.provider = provider;
        this.returnUrls = returnUrls;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * @throws com.smarthealthfinance.identity.application.exception.WorkspaceNotFoundException sem membership
     * @throws SubscriptionActiveException       já há uma assinatura paga vigente
     * @throws com.smarthealthfinance.monetization.application.exception.BillingUnavailableException provedor fora
     */
    public Result execute(UUID workspaceId, Plan plan, String idempotencyKey) {
        SubscriptionAccess.Member member = access.requireMember(workspaceId);
        if (plan == null || plan == Plan.FREE) {
            throw new InvalidValueException("plan", "NOT_PURCHASABLE");
        }
        String providerKey = BillingIdempotencyKey.scoped(idempotencyKey, "checkout", member.workspaceId());
        Instant now = clock.instant();

        Optional<Subscription> current = subscriptions.findCurrent(member.workspaceId());
        if (current.isPresent() && blocksCheckout(current.get(), now)) {
            throw new SubscriptionActiveException();
        }
        Instant trialEnd = current.map(subscription -> trialEnd(subscription, now)).orElse(null);

        String customerRef = customers.find(member.workspaceId(), provider.code()).orElse(null);
        if (customerRef == null) {
            String created = provider.createCustomer(member.workspaceId(), access.currentUserEmail(), providerKey);
            // Dois checkouts simultâneos criam dois clientes; a sessão usa o que ficou valendo na tabela.
            customerRef = customers.addIfAbsent(member.workspaceId(), provider.code(), created, now);
        }
        CheckoutStarted started = provider.startCheckout(new CheckoutRequest(member.workspaceId(), plan, customerRef,
                trialEnd, returnUrls.checkout(), providerKey));
        log.info("Checkout started workspaceId={} plan={} withTrialEnd={}", member.workspaceId(), plan,
                trialEnd != null);
        return new Result(started.url(), started.expiresAt());
    }

    /** Qualquer assinatura que não seja o trial opt-in e ainda conceda acesso: trocar de plano, não assinar de novo. */
    private static boolean blocksCheckout(Subscription subscription, Instant now) {
        return subscription.origin() != SubscriptionOrigin.TRIAL && subscription.grantsAccess(now);
    }

    /**
     * O fim do trial vigente vira o {@code trial_end} do provedor, se ainda faltar o mínimo que ele aceita; com menos que
     * isso, a cobrança é imediata (ADR-0047 §5.2).
     */
    private Instant trialEnd(Subscription subscription, Instant now) {
        boolean runningTrial = subscription.origin() == SubscriptionOrigin.TRIAL
                && subscription.status() == SubscriptionStatus.TRIALING && subscription.grantsAccess(now);
        if (!runningTrial) {
            return null;
        }
        Duration remaining = Duration.between(now, subscription.currentPeriodEnd());
        return remaining.compareTo(settings.minTrialEnd()) >= 0 ? subscription.currentPeriodEnd() : null;
    }
}
