package com.smarthealthfinance.monetization.application.usecase;

import com.smarthealthfinance.monetization.application.dto.SubscriptionView;
import com.smarthealthfinance.monetization.application.exception.CheckoutNotFoundException;
import com.smarthealthfinance.monetization.application.exception.ProviderObjectNotFoundException;
import com.smarthealthfinance.monetization.application.port.BillingProvider;
import com.smarthealthfinance.monetization.application.port.BillingProvider.CheckoutResult;
import com.smarthealthfinance.monetization.application.service.CurrentSubscriptionView;
import com.smarthealthfinance.monetization.application.service.SubscriptionAccess;
import com.smarthealthfinance.monetization.application.service.SubscriptionSync;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Confirmação no retorno do checkout (ADR-0047 §5.3): busca a sessão no provedor e aplica o resultado, idempotente com o
 * webhook (quem chega primeiro cria; o outro só confere). Sessão inexistente ou de outro Workspace é a mesma 404. Sessão
 * ainda não paga: {@code completed=false} (202).
 */
@Service
public class ConfirmCheckout {

    private static final int MAX_SESSION_ID_LENGTH = 200;

    /** @param completed falso se o provedor ainda não tem a assinatura (a resposta é 202) */
    public record Result(SubscriptionView view, boolean completed) {
    }

    private final SubscriptionAccess access;
    private final BillingProvider provider;
    private final SubscriptionSync sync;
    private final CurrentSubscriptionView currentView;

    public ConfirmCheckout(SubscriptionAccess access, BillingProvider provider, SubscriptionSync sync,
                           CurrentSubscriptionView currentView) {
        this.access = access;
        this.provider = provider;
        this.sync = sync;
        this.currentView = currentView;
    }

    /**
     * @throws com.smarthealthfinance.identity.application.exception.WorkspaceNotFoundException sem membership
     * @throws CheckoutNotFoundException sessão inexistente ou de outro Workspace
     */
    public Result execute(UUID workspaceId, String sessionId) {
        SubscriptionAccess.Member member = access.requireMember(workspaceId);
        if (sessionId == null || sessionId.isBlank() || sessionId.length() > MAX_SESSION_ID_LENGTH) {
            throw new CheckoutNotFoundException();
        }
        CheckoutResult result;
        try {
            result = provider.checkoutResult(sessionId);
        } catch (ProviderObjectNotFoundException e) {
            throw new CheckoutNotFoundException();
        }
        if (!member.workspaceId().equals(result.workspaceId())) {
            throw new CheckoutNotFoundException();
        }
        boolean completed = result.subscription() != null
                && sync.applyCheckout(member.workspaceId(), member.userId(), result.subscription(), null).isPresent();
        return new Result(currentView.of(member.workspaceId()), completed);
    }
}
