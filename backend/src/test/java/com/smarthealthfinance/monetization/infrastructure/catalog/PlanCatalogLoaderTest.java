package com.smarthealthfinance.monetization.infrastructure.catalog;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.InsightsAllowance;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** O catálogo plans-v1 do ADR-0045 §2/§7 e a validação no boot (ADR-0046 §3). */
class PlanCatalogLoaderTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String VALID = """
			{"version": "plans-v1", "provisional": true, "currency": "BRL", "plans": {
			  "FREE": {"price": "0.00", "copilot": null,
			           "insights": {"full": false, "visibleLimit": 3, "riskAlertBonus": 1}, "openFinance": false},
			  "PLUS": {"price": "29.90", "trialDays": 10,
			           "copilot": {"dailyQuestions": 10, "monthlyQuestions": 100, "monthlyInputTokens": 1000000,
			                       "ratePerMinute": 3},
			           "insights": {"full": true}, "openFinance": false},
			  "PRO": {"price": "79.90",
			          "copilot": {"dailyQuestions": 50, "monthlyQuestions": 500, "monthlyInputTokens": 5000000,
			                      "ratePerMinute": 6},
			          "insights": {"full": true}, "openFinance": false}}}
			""";

	@Test
	void shippedCatalogHasTheApprovedNumbers() {
		PlanCatalog catalog = PlanCatalogLoader.load(JSON);

		assertThat(catalog.version()).isEqualTo("plans-v1");
		assertThat(catalog.provisional()).isTrue();
		assertThat(catalog.currency()).isEqualTo("BRL");
		assertThat(catalog.spec(Plan.FREE).price()).isEqualByComparingTo("0.00");
		assertThat(catalog.spec(Plan.FREE).copilot()).isNull();
		assertThat(catalog.spec(Plan.FREE).insights()).isEqualTo(InsightsAllowance.limited(3, 1));
		assertThat(catalog.spec(Plan.PLUS).price()).isEqualTo(new BigDecimal("29.90"));
		assertThat(catalog.spec(Plan.PLUS).copilot()).isEqualTo(new CopilotAllowance(10, 100, 1_000_000, 3));
		assertThat(catalog.spec(Plan.PRO).price()).isEqualTo(new BigDecimal("79.90"));
		assertThat(catalog.spec(Plan.PRO).copilot()).isEqualTo(new CopilotAllowance(50, 500, 5_000_000, 6));
		assertThat(catalog.spec(Plan.PLUS).insights().full()).isTrue();
		assertThat(catalog.trialPlan()).hasValueSatisfying(trial -> {
			assertThat(trial.plan()).isEqualTo(Plan.PLUS);
			assertThat(trial.trialDays()).isEqualTo(10);
		});
		assertThat(catalog.specs()).allSatisfy(spec -> assertThat(spec.openFinance()).isFalse());
	}

	@Test
	void validCatalogParses() {
		assertThat(PlanCatalogLoader.parse(read(VALID)).version()).isEqualTo("plans-v1");
	}

	@Test
	void unknownKeysAreRejected() {
		assertRejected(VALID.replace("\"currency\": \"BRL\",", "\"currency\": \"BRL\", \"surprise\": 1,"));
		assertRejected(VALID.replace("\"ratePerMinute\": 3", "\"ratePerMinute\": 3, \"extra\": 1"));
		assertRejected(VALID.replace("\"riskAlertBonus\": 1", "\"riskAlertBonus\": 1, \"extra\": 1"));
		assertRejected(VALID.replace("\"PRO\": {", "\"ENTERPRISE\": {\"price\": \"1.00\"}, \"PRO\": {"));
	}

	@Test
	void negativeOrNonIntegerLimitsAreRejected() {
		assertRejected(VALID.replace("\"dailyQuestions\": 10", "\"dailyQuestions\": -1"));
		assertRejected(VALID.replace("\"dailyQuestions\": 10", "\"dailyQuestions\": 10.5"));
		assertRejected(VALID.replace("\"dailyQuestions\": 10", "\"dailyQuestions\": \"10\""));
		assertRejected(VALID.replace("\"visibleLimit\": 3", "\"visibleLimit\": -3"));
	}

	@Test
	void priceMustBeADecimalStringWithTwoPlaces() {
		assertRejected(VALID.replace("\"29.90\"", "\"29.9\""));
		assertRejected(VALID.replace("\"29.90\"", "\"29.900\""));
		assertRejected(VALID.replace("\"29.90\"", "29.90"));
		assertRejected(VALID.replace("\"29.90\"", "\"-29.90\""));
		assertRejected(VALID.replace("\"29.90\"", "\"1e2\""));
	}

	@Test
	void everyPlanMustBePresentAndFreeMustHaveNoCopilot() {
		assertRejected(VALID.replace("\"PRO\": {", "\"PRO_X\": {"));
		assertRejected(VALID.replace("\"copilot\": null,", "\"copilot\": {\"dailyQuestions\": 1, "
				+ "\"monthlyQuestions\": 1, \"monthlyInputTokens\": 1, \"ratePerMinute\": 1},"));
		assertRejected(VALID.replace("\"price\": \"0.00\"", "\"price\": \"1.00\""));
	}

	@Test
	void zeroCopilotLimitsAreRejected() {
		assertRejected(VALID.replace("\"dailyQuestions\": 10", "\"dailyQuestions\": 0"));
		assertRejected(VALID.replace("\"monthlyQuestions\": 100", "\"monthlyQuestions\": 0"));
		assertRejected(VALID.replace("\"monthlyInputTokens\": 1000000", "\"monthlyInputTokens\": 0"));
		assertRejected(VALID.replace("\"ratePerMinute\": 3", "\"ratePerMinute\": 0"));
		assertRejected(VALID.replace("\"ratePerMinute\": 6", "\"ratePerMinute\": 0"));
	}

	@Test
	void paidPlansNeedCopilotAndFullInsights() {
		for (String plan : new String[] { "PLUS", "PRO" }) {
			JsonNode withoutCopilot = read(VALID);
			((ObjectNode) withoutCopilot.get("plans").get(plan)).putNull("copilot");
			assertThatThrownBy(() -> PlanCatalogLoader.parse(withoutCopilot)).isInstanceOf(IllegalStateException.class);

			JsonNode limitedInsights = read(VALID);
			((ObjectNode) limitedInsights.get("plans").get(plan)).set("insights",
					read("{\"full\": false, \"visibleLimit\": 3, \"riskAlertBonus\": 1}"));
			assertThatThrownBy(() -> PlanCatalogLoader.parse(limitedInsights)).isInstanceOf(IllegalStateException.class);
		}
	}

	@Test
	void rejectionDoesNotEchoTheContent() {
		String json = VALID.replace("\"currency\": \"BRL\",", "\"currency\": \"BRL\", \"secretKey\": 1,");

		assertThatThrownBy(() -> PlanCatalogLoader.parse(read(json))).isInstanceOf(IllegalStateException.class)
				.hasMessageNotContaining("secretKey");
	}

	@Test
	void missingResourceFailsTheBoot() {
		assertThatThrownBy(() -> PlanCatalogLoader.load(JSON, "monetization/does-not-exist.json"))
				.isInstanceOf(IllegalStateException.class);
	}

	private static void assertRejected(String json) {
		assertThatThrownBy(() -> PlanCatalogLoader.parse(read(json))).isInstanceOf(IllegalStateException.class);
	}

	private static JsonNode read(String json) {
		return JSON.readTree(json);
	}

}
