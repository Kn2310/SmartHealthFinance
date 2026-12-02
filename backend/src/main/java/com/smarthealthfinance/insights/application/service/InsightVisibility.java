package com.smarthealthfinance.insights.application.service;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.insights.application.port.InsightStore;
import com.smarthealthfinance.insights.domain.enums.InsightDetector;
import com.smarthealthfinance.insights.domain.enums.InsightStatus;
import com.smarthealthfinance.insights.domain.model.Insight;
import com.smarthealthfinance.insights.domain.service.InsightRules;
import com.smarthealthfinance.monetization.application.port.EntitlementReader;
import com.smarthealthfinance.monetization.domain.valueobject.InsightsAllowance;
import com.smarthealthfinance.shared.domain.EntitlementRequiredException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * O que o plano deixa ver dos Insights ativos (ADR-0045 §3, ADR-0046 §9): no Free, os primeiros ativos na ordem da
 * lista (ADR-0021 §3) mais um alerta de risco se nenhum estiver entre eles; no plano completo, todos. Só exposição: a
 * geração, os detectores e a pontuação não mudam, e nada é apagado. Leitura dos entitlements falhando aplica a regra do
 * Free, sem erro ao usuário.
 */
@Service
public class InsightVisibility {

    /** A regra do Free do catálogo {@code plans-v1}, usada quando a leitura dos entitlements falha. */
    static final InsightsAllowance FREE_RULE = InsightsAllowance.limited(3, 1);

    public static final String ENTITLEMENT = "INSIGHTS_FULL";
    public static final String REQUIRED_PLAN = "PLUS";

    /** Teto da leitura dos ativos (um Workspace tem dezenas, não milhares). */
    public static final int ACTIVE_LIMIT = 500;

    private final EntitlementReader entitlements;
    private final InsightStore store;
    private final MeterRegistry meters;

    public InsightVisibility(EntitlementReader entitlements, InsightStore store, MeterRegistry meters) {
        this.entitlements = entitlements;
        this.store = store;
        this.meters = meters;
    }

    /** O que o plano do Workspace mostra; a regra do Free se a leitura falhar. */
    public InsightsAllowance allowance(WorkspaceId workspaceId) {
        try {
            return entitlements.current(workspaceId).insights();
        } catch (RuntimeException e) {
            meters.counter("shf.entitlement.read.failed", "consumer", "INSIGHTS").increment();
            return FREE_RULE;
        }
    }

    /** Os ativos da versão corrente, na ordem da lista. */
    public List<Insight> actives(WorkspaceId workspaceId) {
        return store.findPage(workspaceId, InsightRules.ALGORITHM_VERSION, InsightStatus.ACTIVE, null, null, 0,
                ACTIVE_LIMIT);
    }

    /**
     * Os visíveis entre os {@code actives} (na ordem recebida): os {@code visibleLimit} primeiros e, se nenhum alerta de
     * risco estiver entre eles, os primeiros {@code riskAlertBonus} alertas de risco da lista. Plano completo = todos.
     */
    public static List<Insight> select(List<Insight> actives, InsightsAllowance allowance) {
        if (allowance.full()) {
            return actives;
        }
        int limit = Math.min(allowance.visibleLimit(), actives.size());
        Set<UUID> shown = new HashSet<>();
        boolean hasAlert = false;
        for (Insight insight : actives.subList(0, limit)) {
            shown.add(insight.id());
            hasAlert |= isRiskAlert(insight);
        }
        if (!hasAlert) {
            int bonus = allowance.riskAlertBonus();
            for (Insight insight : actives.subList(limit, actives.size())) {
                if (bonus > 0 && isRiskAlert(insight)) {
                    shown.add(insight.id());
                    bonus--;
                }
            }
        }
        List<Insight> visible = new ArrayList<>(shown.size());
        for (Insight insight : actives) {
            if (shown.contains(insight.id())) {
                visible.add(insight);
            }
        }
        return visible;
    }

    /**
     * Alerta de risco (ADR-0045 §3): D14 vencida ({@code INVOICE_DUE} com sujeito terminado em {@code |OVERDUE},
     * ADR-0028 §4) ou D15 ({@code BALANCE_MAY_GO_NEGATIVE}, ADR-0032 §3). Um D14 {@code DUE_SOON} não é.
     */
    public static boolean isRiskAlert(Insight insight) {
        return insight.detector() == InsightDetector.BALANCE_MAY_GO_NEGATIVE
                || insight.detector() == InsightDetector.INVOICE_DUE && insight.subject().endsWith("|OVERDUE");
    }

    /**
     * Uma leitura do plano e dos ativos para a requisição inteira: o que o plano deixa ver e os ativos visíveis na
     * ordem da lista. Quem precisa dos dois reutiliza este valor em vez de ler de novo.
     */
    public record Exposure(InsightsAllowance allowance, List<Insight> visible) {
    }

    /** Lê o plano e os ativos uma vez e já aplica o corte. */
    public Exposure exposure(WorkspaceId workspaceId) {
        InsightsAllowance allowance = allowance(workspaceId);
        return new Exposure(allowance, select(actives(workspaceId), allowance));
    }

    /** Os ativos visíveis no plano do Workspace (lê o plano e os ativos uma vez). */
    public List<Insight> visible(WorkspaceId workspaceId) {
        return exposure(workspaceId).visible();
    }

    /**
     * Barra o detalhe e as ações de um insight ativo oculto. Os demais estados (dispensado, resolvido, expirado) não
     * têm corte: no Free só um visível pode ter sido dispensado (ADR-0046 §9). Lê o plano uma vez, e os ativos só
     * quando o plano tem corte.
     *
     * @throws EntitlementRequiredException o insight está oculto no plano do Workspace
     */
    public void requireVisible(WorkspaceId workspaceId, Insight insight) {
        if (insight.status() != InsightStatus.ACTIVE) {
            return;
        }
        InsightsAllowance allowance = allowance(workspaceId);
        if (allowance.full()) {
            return;
        }
        requireVisible(insight, select(actives(workspaceId), allowance));
    }

    /** Barra o insight ativo que não está entre os {@code visible} já lidos (ver {@link #exposure}). */
    public void requireVisible(Insight insight, Exposure exposure) {
        if (insight.status() == InsightStatus.ACTIVE && !exposure.allowance().full()) {
            requireVisible(insight, exposure.visible());
        }
    }

    private void requireVisible(Insight insight, List<Insight> visible) {
        if (visible.stream().noneMatch(shown -> shown.id().equals(insight.id()))) {
            meters.counter("shf.entitlement.denied", "entitlement", ENTITLEMENT).increment();
            throw new EntitlementRequiredException(ENTITLEMENT, REQUIRED_PLAN);
        }
    }
}
