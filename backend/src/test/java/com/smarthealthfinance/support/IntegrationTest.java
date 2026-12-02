package com.smarthealthfinance.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Base dos testes de integração: aplicação completa + PostgreSQL, RabbitMQ e Redis reais.
 * Todas as subclasses compartilham o mesmo contexto (e containers) — não adicione configuração por classe.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, ProbeController.class, EntitlementTestSwitches.class })
public abstract class IntegrationTest {

	@Autowired
	protected MockMvcTester mvc;

	/** A flag de monetização e a falha do módulo voltam ao padrão (desligada, sem falha) antes de cada teste. */
	@BeforeEach
	void resetEntitlementSwitches() {
		EntitlementTestSwitches.reset();
	}

}
