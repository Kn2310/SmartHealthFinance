package com.smarthealthfinance.copilot.application.usecase;

import com.smarthealthfinance.copilot.application.exception.CopilotUnavailableException;
import com.smarthealthfinance.copilot.application.port.DataScopeReader;
import com.smarthealthfinance.copilot.application.service.CopilotAdmission;
import com.smarthealthfinance.copilot.application.service.QuotaUsage;
import com.smarthealthfinance.monetization.application.port.EntitlementReader;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Uso do Copilot no Workspace (ADR-0040 §8): perguntas do mês e do dia de negócio contadas no ledger com a mesma
 * regra da quota ({@link QuotaUsage}), os limites e o nome do plano (ADR-0046 §8) e o recorte de dados que o Copilot
 * enxerga. Exige só membership: não envia nada ao modelo, então não exige consentimento. No Free os limites são 0 e o
 * uso já registrado continua visível.
 */
@Service
public class GetCopilotUsage {

    private static final CopilotAllowance NO_COPILOT = new CopilotAllowance(0, 0, 0, 0);

    /** Janela de quota. */
    public record Window(long used, long limit, Instant resetsAt) {
    }

    /**
     * Resultado; {@code dataScope} vazio quando não há dados. {@code plan}: {@code FREE}, {@code PLUS} ou
     * {@code PRO}. {@code provisional}: os limites do catálogo ainda não foram calibrados.
     */
    public record Usage(Window month, Window day, Optional<DataScopeReader.Scope> dataScope, boolean provisional,
                        String plan) {
    }

    private final CopilotAdmission admission;
    private final QuotaUsage quota;
    private final DataScopeReader dataScope;
    private final EntitlementReader entitlements;
    private final MeterRegistry meters;

    public GetCopilotUsage(CopilotAdmission admission, QuotaUsage quota, DataScopeReader dataScope,
                           EntitlementReader entitlements, MeterRegistry meters) {
        this.admission = admission;
        this.quota = quota;
        this.dataScope = dataScope;
        this.entitlements = entitlements;
        this.meters = meters;
    }

    /**
     * @throws com.smarthealthfinance.identity.application.exception.WorkspaceNotFoundException sem membership
     * @throws CopilotUnavailableException a leitura dos entitlements falhou (o plano não pode ser inventado)
     */
    public Usage execute(UUID workspaceId) {
        CopilotAdmission.Member member = admission.requireMember(workspaceId);
        Entitlements plan = read(member);
        CopilotAllowance allowance = plan.copilot() == null ? NO_COPILOT : plan.copilot();
        QuotaUsage.Snapshot snapshot = quota.questions(member.workspaceId(), allowance);
        return new Usage(window(snapshot.month()), window(snapshot.day()), dataScope.read(workspaceId),
                plan.provisional(), plan.plan().name());
    }

    private Entitlements read(CopilotAdmission.Member member) {
        try {
            return entitlements.current(member.workspaceId());
        } catch (RuntimeException e) {
            meters.counter("shf.entitlement.read.failed", "consumer", "COPILOT_USAGE").increment();
            throw new CopilotUnavailableException();
        }
    }

    private static Window window(QuotaUsage.Window window) {
        return new Window(window.used(), window.limit(), window.resetsAt());
    }
}
