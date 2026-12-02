package com.smarthealthfinance.insights.application.service;

import com.smarthealthfinance.health.domain.enums.Confidence;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.insights.domain.enums.Importance;
import com.smarthealthfinance.insights.domain.enums.InsightDetector;
import com.smarthealthfinance.insights.domain.enums.InsightStatus;
import com.smarthealthfinance.insights.domain.model.Insight;
import com.smarthealthfinance.insights.domain.model.InsightAction;
import com.smarthealthfinance.insights.domain.model.InsightContent;
import com.smarthealthfinance.insights.domain.model.InsightEvidence;
import com.smarthealthfinance.insights.domain.model.InsightRefs;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import com.smarthealthfinance.monetization.domain.valueobject.InsightsAllowance;
import com.smarthealthfinance.shared.domain.EntitlementRequiredException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A regra do Free sobre os insights ativos (ADR-0045 §3, ADR-0046 §9): os 3 primeiros na ordem da lista mais 1 alerta
 * de risco (D14 vencida ou D15) se nenhum alerta estiver entre os 3; um D14 DUE_SOON não conta. Notação de cada ativo:
 * n = comum, o = D14 OVERDUE, d = D14 DUE_SOON, f = D15 (saldo pode ficar negativo).
 */
class InsightVisibilityTest {

	private static final WorkspaceId WORKSPACE = new WorkspaceId(UUID.randomUUID());
	private static final InsightsAllowance FREE = InsightsAllowance.limited(3, 1);

	@ParameterizedTest(name = "ativos [{0}] => visíveis nas posições [{1}]")
	@CsvSource(nullValues = "-", value = {
			"-,       -",
			"n,       0",
			"nn,      0 1",
			"nnn,     0 1 2",
			"nnnn,    0 1 2",
			"nnnnnn,  0 1 2",
			// alerta fora dos 3: o primeiro da lista entra, e só ele
			"nnnno,   0 1 2 4",
			"nnnnf,   0 1 2 4",
			"nnnfof,  0 1 2 3",
			"nnnnnno, 0 1 2 6",
			// alerta dentro dos 3: não há bônus, mesmo com outro alerta depois
			"onnnn,   0 1 2",
			"nnonn,   0 1 2",
			"nnonnf,  0 1 2",
			"nnfnno,  0 1 2",
			// D14 DUE_SOON não é alerta de risco: o bônus ainda vale e ele não o consome
			"nndnno,  0 1 2 5",
			"dddno,   0 1 2 4",
			"nnndn,   0 1 2",
			"nnnddd,  0 1 2",
			// um alerta no limite exato
			"nnnfnn,  0 1 2 3",
			"fnnnno,  0 1 2"})
	void freeSeesTheFirstThreePlusOneRiskAlert(String actives, String expected) {
		List<Insight> list = insights(actives == null ? "" : actives);

		List<Insight> visible = InsightVisibility.select(list, FREE);

		List<Integer> positions = new ArrayList<>();
		for (Insight insight : visible) {
			positions.add(list.indexOf(insight));
		}
		assertThat(positions).as("na ordem da lista").isEqualTo(expected == null ? List.of()
				: java.util.Arrays.stream(expected.trim().split("\\s+")).map(Integer::parseInt).toList());
		assertThat(visible.size()).as("no máximo 4").isLessThanOrEqualTo(4);
	}

	@Test
	void fullPlanSeesEverything() {
		List<Insight> list = insights("nnnnnnofd");

		assertThat(InsightVisibility.select(list, InsightsAllowance.unlimited())).isEqualTo(list);
	}

	@Test
	void riskAlertIsOverdueInvoiceOrNegativeBalanceOnly() {
		assertThat(InsightVisibility.isRiskAlert(insight(InsightDetector.INVOICE_DUE, "card-1|OVERDUE"))).isTrue();
		assertThat(InsightVisibility.isRiskAlert(insight(InsightDetector.INVOICE_DUE, "card-1|DUE_SOON"))).isFalse();
		assertThat(InsightVisibility.isRiskAlert(insight(InsightDetector.BALANCE_MAY_GO_NEGATIVE, "2026-11"))).isTrue();
		assertThat(InsightVisibility.isRiskAlert(insight(InsightDetector.CARD_UTILIZATION_HIGH, "card-1|OVERDUE")))
				.as("só o detector INVOICE_DUE").isFalse();
		assertThat(InsightVisibility.isRiskAlert(insight(InsightDetector.LOW_RESERVE, "x"))).isFalse();
	}

	@Test
	void theBonusFollowsTheCatalogAllowance() {
		List<Insight> list = insights("nnnnoo");

		assertThat(InsightVisibility.select(list, InsightsAllowance.limited(3, 0))).hasSize(3);
		assertThat(InsightVisibility.select(list, InsightsAllowance.limited(3, 2))).hasSize(5);
		assertThat(InsightVisibility.select(list, InsightsAllowance.limited(1, 1))).hasSize(2);
		assertThat(InsightVisibility.select(list, InsightsAllowance.limited(0, 1))).hasSize(1);
	}

	@Test
	void failingReadFallsBackToTheFreeRuleAndCountsIt() {
		SimpleMeterRegistry meters = new SimpleMeterRegistry();
		InsightVisibility visibility = new InsightVisibility(workspace -> {
			throw new IllegalStateException("monetization down");
		}, null, meters);

		assertThat(visibility.allowance(WORKSPACE)).isEqualTo(FREE);
		assertThat(meters.counter("shf.entitlement.read.failed", "consumer", "INSIGHTS").count()).isEqualTo(1.0);
	}

	@Test
	void workingReadUsesThePlanAllowance() {
		InsightVisibility plus = new InsightVisibility(workspace -> entitlements(InsightsAllowance.unlimited()), null,
				new SimpleMeterRegistry());
		InsightVisibility free = new InsightVisibility(workspace -> entitlements(FREE), null,
				new SimpleMeterRegistry());

		assertThat(plus.allowance(WORKSPACE).full()).isTrue();
		assertThat(free.allowance(WORKSPACE)).isEqualTo(FREE);
	}

	@Test
	void onlyActiveInsightsCanBeHidden() {
		// O store é nulo: dispensado (ou plano completo) nunca chega a consultar os ativos.
		InsightVisibility full = new InsightVisibility(workspace -> entitlements(InsightsAllowance.unlimited()), null,
				new SimpleMeterRegistry());
		Insight dismissed = insight(InsightDetector.CATEGORY_SPIKE, "x", InsightStatus.DISMISSED);
		InsightVisibility free = new InsightVisibility(workspace -> entitlements(FREE), null,
				new SimpleMeterRegistry());

		full.requireVisible(WORKSPACE, insight(InsightDetector.CATEGORY_SPIKE, "x"));
		free.requireVisible(WORKSPACE, dismissed);
	}

	@Test
	void hiddenInsightIsDeniedWithTheEntitlementAndRequiredPlan() {
		List<Insight> list = insights("nnnnn");
		InsightVisibility free = new InsightVisibility(workspace -> entitlements(FREE), storeWith(list),
				new SimpleMeterRegistry());

		free.requireVisible(WORKSPACE, list.get(2));
		assertThatThrownBy(() -> free.requireVisible(WORKSPACE, list.get(3)))
				.isInstanceOfSatisfying(EntitlementRequiredException.class, e -> {
					assertThat(e.entitlement()).isEqualTo("INSIGHTS_FULL");
					assertThat(e.requiredPlan()).isEqualTo("PLUS");
				});
	}

	// ---------------------------------------------------------------------------------------------------------------

	private static com.smarthealthfinance.insights.application.port.InsightStore storeWith(List<Insight> actives) {
		return (com.smarthealthfinance.insights.application.port.InsightStore) java.lang.reflect.Proxy.newProxyInstance(
				InsightVisibilityTest.class.getClassLoader(),
				new Class<?>[] { com.smarthealthfinance.insights.application.port.InsightStore.class },
				(proxy, method, args) -> {
					if (method.getName().equals("findPage")) {
						return actives;
					}
					throw new UnsupportedOperationException(method.getName());
				});
	}

	private static Entitlements entitlements(InsightsAllowance insights) {
		boolean full = insights.full();
		return new Entitlements(full ? Plan.PLUS : Plan.FREE, null, "plans-v1", true,
				full ? new CopilotAllowance(10, 100, 1_000_000, 3) : null, insights, false);
	}

	private static List<Insight> insights(String notation) {
		List<Insight> list = new ArrayList<>();
		for (char c : notation.toCharArray()) {
			list.add(switch (c) {
				case 'n' -> insight(InsightDetector.CATEGORY_SPIKE, "category-" + list.size());
				case 'o' -> insight(InsightDetector.INVOICE_DUE, "card-" + list.size() + "|OVERDUE");
				case 'd' -> insight(InsightDetector.INVOICE_DUE, "card-" + list.size() + "|DUE_SOON");
				case 'f' -> insight(InsightDetector.BALANCE_MAY_GO_NEGATIVE, "2026-11-" + list.size());
				default -> throw new IllegalArgumentException("notação: " + c);
			});
		}
		return list;
	}

	private static Insight insight(InsightDetector detector, String subject) {
		return insight(detector, subject, InsightStatus.ACTIVE);
	}

	private static Insight insight(InsightDetector detector, String subject, InsightStatus status) {
		Instant now = Instant.parse("2026-11-10T10:00:00Z");
		InsightContent content = new InsightContent("t", "s", "assunto", null, null,
				new InsightEvidence(List.of(), List.of(), List.of(), "c", List.of(), List.of()),
				List.of(InsightAction.primary(com.smarthealthfinance.insights.domain.enums.ActionKind.VIEW_ANALYSIS,
						"Ver", Map.of())), InsightRefs.none());
		return new Insight(UUID.randomUUID(), WORKSPACE.value(), UUID.randomUUID().toString(), "insights-v3", detector,
				"2026-11", subject, status, null, Importance.INFORMATIVE, 50, 50, Confidence.HIGH, 10, null, null,
				false, content, null, status == InsightStatus.DISMISSED ? now : null, null, null, 1, now, now, now);
	}

}
