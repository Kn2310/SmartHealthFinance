package com.smarthealthfinance.support;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.port.EntitlementReader;
import com.smarthealthfinance.monetization.application.port.MonetizationSettings;
import com.smarthealthfinance.monetization.application.service.SubscriptionEntitlements;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Chaves de teste do módulo de monetização, no contexto compartilhado das ITs (sem contexto novo por classe):
 * <ul>
 *   <li>{@link #enforce(boolean)}: a flag {@code shf.monetization.enforcement} (ADR-0046 §12). O padrão dos testes é
 *       desligada, como em produção nesta parte, para as suítes existentes seguirem no Plus implícito; os testes do
 *       módulo ligam a flag;</li>
 *   <li>{@link #failReads(boolean)}: faz o {@link EntitlementReader} lançar, simulando o módulo indisponível
 *       (ADR-0046 §11).</li>
 * </ul>
 * {@link IntegrationTest} restaura o padrão antes de cada teste.
 */
@TestConfiguration(proxyBeanMethods = false)
public class EntitlementTestSwitches {

	private static volatile boolean enforcement = false;

	private static volatile boolean failing = false;

	public static void enforce(boolean value) {
		enforcement = value;
	}

	public static void failReads(boolean value) {
		failing = value;
	}

	static void reset() {
		enforcement = false;
		failing = false;
	}

	@Bean
	@Primary
	MonetizationSettings switchableMonetizationSettings() {
		return () -> enforcement;
	}

	@Bean
	@Primary
	EntitlementReader failingEntitlementReader(SubscriptionEntitlements real) {
		return new EntitlementReader() {
			@Override
			public Entitlements current(WorkspaceId workspaceId) {
				if (failing) {
					throw new IllegalStateException("monetization unavailable");
				}
				return real.current(workspaceId);
			}
		};
	}

}
