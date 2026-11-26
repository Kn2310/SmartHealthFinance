package com.smarthealthfinance.monetization;

import com.jayway.jsonpath.JsonPath;
import com.smarthealthfinance.identity.IdentityTables;
import com.smarthealthfinance.support.EntitlementTestSwitches;
import com.smarthealthfinance.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.smarthealthfinance.identity.IdentityFixtures.ISSUER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/**
 * Módulo de monetização indisponível (ADR-0046 §11, ADR-0045 §8): o núcleo financeiro nunca o consulta e responde
 * igual; o Copilot fecha com 503 (ver CopilotEntitlementsIT) e os Insights seguem no corte do Free (ver
 * InsightEntitlementsIT).
 */
class MonetizationUnavailableIT extends IntegrationTest {

	private static final String WS = "/api/v1/workspaces/{id}";

	/** Leituras do núcleo financeiro, do Health, do Forecast e dos Objetivos. */
	private static final List<String> CORE_READS = List.of(WS + "/accounts", WS + "/transactions", WS + "/overview",
			WS + "/cards", WS + "/categories", WS + "/health", WS + "/health/status", WS + "/forecast/status",
			WS + "/goals", WS + "/consents");

	@Autowired
	JdbcTemplate jdbc;

	private String workspace;

	@BeforeEach
	void setUp() throws Exception {
		IdentityTables.clean(jdbc);
		EntitlementTestSwitches.enforce(true);
		workspace = JsonPath.read(body(mvc.post().uri("/api/v1/users/me").with(ana()).exchange()), "$.workspaceId");
		MvcTestResult account = mvc.post().uri(WS + "/accounts", workspace).with(ana())
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Conta Aurora\", \"type\": \"CHECKING\"}")
				.exchange();
		assertThat(account).hasStatus(HttpStatus.CREATED);
	}

	@Test
	void financialCoreRespondsTheSameWhenTheModuleIsDown() throws Exception {
		Map<String, String> healthy = readAll();

		EntitlementTestSwitches.failReads(true);
		Map<String, String> down = readAll();

		assertThat(healthy).hasSize(CORE_READS.size());
		assertThat(down).isEqualTo(healthy);
		healthy.forEach((uri, status) -> assertThat(status).as(uri).startsWith("200"));
	}

	@Test
	void creatingFinancialDataWorksWhileTheModuleIsDown() {
		EntitlementTestSwitches.failReads(true);

		MvcTestResult created = mvc.post().uri(WS + "/accounts", workspace).with(ana())
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Reserva\", \"type\": \"SAVINGS\"}")
				.exchange();

		assertThat(created).hasStatus(HttpStatus.CREATED);
	}

	/** Status e corpo de cada leitura (o traceId, que muda por requisição, fica de fora). */
	private Map<String, String> readAll() throws Exception {
		Map<String, String> responses = new LinkedHashMap<>();
		for (String uri : CORE_READS) {
			MvcTestResult result = mvc.get().uri(uri, workspace).with(ana()).exchange();
			responses.put(uri, result.getResponse().getStatus() + " " + body(result));
		}
		return responses;
	}

	private static String body(MvcTestResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static RequestPostProcessor ana() {
		return jwt().jwt(t -> t.subject("sub-ana").claim("iss", ISSUER).claim("email", "ana@example.com")
				.claim("name", "Nome"));
	}

}
