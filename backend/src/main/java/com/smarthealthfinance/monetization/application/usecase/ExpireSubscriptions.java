package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.exception.BillingSyncException;
import com.smarthealthfinance.monetization.application.exception.BillingUnavailableException;
import com.smarthealthfinance.monetization.application.exception.ProviderObjectNotFoundException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingProvider.ProviderSubscription;
import com.smarthealthfinance.monetization.application.port.BillingSettings;
import com.smarthealthfinance.monetization.application.service.SubscriptionSync;
import com.smarthealthfinance.monetization.domain.enums.SubscriptionStatus;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Job de expiração (ADR-0046 §7): move para {@code EXPIRED} o que passou do fim do trial ou do ciclo cancelado
 * ({@code currentPeriodEnd}) ou da carência ({@code graceEndsAt}), com auditoria e eventos. Idempotente: uma linha já
 * expirada não é devolvida pela varredura, e a linha travada barra duas instâncias.
 *
 * <p>Uma assinatura do provedor vencida não expira às cegas (adendo ao ADR-0047): antes, o job consulta o provedor e
 * aplica o que ele diz (causa deduzida do antes e do depois); se o provedor diz que ela segue viva e o prazo local já não vale,
 * ou o fim do período passou, expira como antes. Com o provedor fora, a linha só expira depois de
 * {@code shf.billing.expiry-grace-margin} (24 h) além do prazo. Trial sem provedor e suporte expiram como sempre. O
 * atraso do job não concede nada a mais, porque os entitlements já são resolvidos pelas datas.
 */
@Service
public class ExpireSubscriptions {

    /** Linhas por execução; o que sobrar fica para a execução seguinte. */
    public static final int BATCH_LIMIT = 500;

    private static final Logger log = LoggerFactory.getLogger(ExpireSubscriptions.class);

    private final SubscriptionRepository subscriptions;
    private final SubscriptionSync sync;
    private final BillingProvider provider;
    private final BillingSettings settings;
    private final Clock clock;
    private final MeterRegistry meters;

    public ExpireSubscriptions(SubscriptionRepository subscriptions, SubscriptionSync sync, BillingProvider provider,
                               BillingSettings settings, Clock clock, MeterRegistry meters) {
        this.subscriptions = subscriptions;
        this.sync = sync;
        this.provider = provider;
        this.settings = settings;
        this.clock = clock;
        this.meters = meters;
    }

    /** @return quantas assinaturas expiraram */
    public int execute() {
        Instant now = clock.instant();
        List<Subscription> due = subscriptions.findDue(now, BATCH_LIMIT);
        int expired = 0;
        for (Subscription row : due) {
            try {
                if (decide(row, now) == Decision.EXPIRE && sync.expireIfDue(row.workspaceId(), row.id())) {
                    expired++;
                }
            } catch (BillingSyncException e) {
                log.warn("Expiry skipped subscriptionId={} code={}", row.id(), e.code());
            } catch (RuntimeException e) {
                // Uma linha com erro não derruba o lote: só a classe e o id, nunca a mensagem; as demais seguem.
                meters.counter("shf.subscriptions.expiry.failures").increment();
                log.warn("Expiry failed subscriptionId={} error={}", row.id(), e.getClass().getSimpleName());
            }
        }
        if (expired > 0) {
            meters.counter("shf.subscriptions.expired").increment(expired);
        }
        log.info("Subscriptions expired count={}", expired);
        return expired;
    }

    /**
     * Decide o destino da linha vencida. Uma linha do provedor é conferida com ele antes; o que ele disser
     * é aplicado (pode até expirá-la ou renová-la), e só expira aqui se continuar vencida.
     */
    private Decision decide(Subscription row, Instant now) {
        if (row.providerSubscriptionId().isEmpty() || row.provider().filter(provider.code()::equals).isEmpty()) {
            return Decision.EXPIRE;
        }
        ProviderSubscription snapshot;
        try {
            snapshot = provider.fetch(row.providerSubscriptionId().get());
        } catch (BillingUnavailableException e) {
            Instant deadline = row.deadline().orElse(now);
            boolean pastMargin = !now.isBefore(deadline.plus(settings.expiryGraceMargin()));
            log.warn("Expiry check without the provider subscriptionId={} pastMargin={}", row.id(), pastMargin);
            return pastMargin ? Decision.EXPIRE : Decision.WAIT;
        } catch (ProviderObjectNotFoundException e) {
            return Decision.EXPIRE;
        }
        // O provedor pode já ter encerrado (a aplicação expira a linha, e não é o job quem a expirou) ou renovado (o
        // prazo deixa de estar vencido). A causa é a deduzida do antes e do depois, como em qualquer webhook.
        boolean ended = sync.apply(snapshot, null, null, null, null)
                .map(applied -> applied.subscription().status() == SubscriptionStatus.EXPIRED).orElse(false);
        return ended ? Decision.ALREADY_ENDED : Decision.EXPIRE;
    }

    /** O que fazer com uma linha vencida: esperar o provedor, expirar agora, ou já encerrada pelo provedor (não conta). */
    private enum Decision {
        WAIT,
        EXPIRE,
        ALREADY_ENDED
    }
}
