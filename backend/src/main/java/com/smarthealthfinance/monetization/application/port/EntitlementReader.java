package com.smarthealthfinance.monetization.application.port;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;

/**
 * A única parte do módulo de monetização que outro módulo pode usar, junto do record {@link Entitlements} (ADR-0046
 * §1, §10). O chamador já autorizou o Workspace. Sem cache: a mudança vale na próxima leitura (ADR-0045 §8). Lança se o
 * módulo estiver indisponível: o Copilot falha fechado e os Insights aplicam a regra do Free.
 */
public interface EntitlementReader {

    /** O que o Workspace pode usar agora: Free se não há assinatura vigente. */
    Entitlements current(WorkspaceId workspaceId);
}
