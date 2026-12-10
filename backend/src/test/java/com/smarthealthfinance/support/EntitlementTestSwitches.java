package com.smarthealthfinance.support;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.application.port.EntitlementReader;
import com.smarthealthfinance.monetization.application.port.MonetizationSettings;
import com.smarthealthfinance.monetization.domain.enums.BillingProviderCode;
import com.smarthealthfinance.monetization.application.service.SubscriptionEntitlements;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.repository.SubscriptionRepository;
import com.smarthealthfinance.monetization.infrastructure.persistence.adapter.JpaSubscriptionRepository;
import com.smarthealthfinance.monetization.domain.valueobject.Entitlements;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Chaves de teste do módulo de monetização, no contexto compartilhado das ITs (sem contexto novo por classe):
 * <ul>
 *   <li>{@link #enforce(boolean)}: a flag {@code shf.monetization.enforcement} (ADR-0046 §12). O padrão dos testes é
 *       desligada, como em produção nesta parte, para as suítes existentes seguirem no Plus implícito; os testes do
 *       módulo ligam a flag;</li>
 *   <li>{@link #failReads(boolean)}: faz o {@link EntitlementReader} lançar, simulando o módulo indisponível
 *       (ADR-0046 §11), por cima do leitor real;</li>
 *   <li>{@link #failRepository(RepositoryFailure)}: faz o {@code SubscriptionRepository} lançar de dentro do leitor
 *       real, na transação dele: uma exceção comum ou um erro SQL que aborta a transação do Postgres.</li>
 * </ul>
 * {@link IntegrationTest} restaura o padrão antes de cada teste.
 */
@TestConfiguration(proxyBeanMethods = false)
public class EntitlementTestSwitches {

	private static volatile boolean enforcement = false;

	private static volatile boolean failing = false;

	private static volatile RepositoryFailure repositoryFailure = RepositoryFailure.NONE;

	/** Como a leitura da assinatura falha dentro do leitor real. */
	public enum RepositoryFailure {

		NONE, THROW, SQL_ERROR

	}

	public static void enforce(boolean value) {
		enforcement = value;
	}

	public static void failReads(boolean value) {
		failing = value;
	}

	public static void failRepository(RepositoryFailure value) {
		repositoryFailure = value;
	}

	static void reset() {
		enforcement = false;
		failing = false;
		repositoryFailure = RepositoryFailure.NONE;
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

	/** Troca o repositório de assinaturas por um que falha sob demanda; o resto delega ao real. */
	@Bean
	@Primary
	SubscriptionRepository failingSubscriptionRepository(JpaSubscriptionRepository real, JdbcTemplate jdbc) {
		return new SubscriptionRepository() {
			@Override
			public Optional<Subscription> findCurrent(WorkspaceId workspaceId) {
				switch (repositoryFailure) {
					case THROW -> throw new IllegalStateException("subscriptions unavailable");
					// Mesma conexão da transação do leitor: o erro SQL a deixa abortada no Postgres.
					case SQL_ERROR -> jdbc.queryForObject("select 1 / 0", Integer.class);
					case NONE -> {
					}
				}
				return real.findCurrent(workspaceId);
			}

			@Override
			public Optional<Subscription> findCurrentForUpdate(WorkspaceId workspaceId) {
				return real.findCurrentForUpdate(workspaceId);
			}

			@Override
			public Optional<Subscription> findByProviderRefForUpdate(String providerSubscriptionId) {
				return real.findByProviderRefForUpdate(providerSubscriptionId);
			}

			@Override
			public List<Subscription> findReconcilable(BillingProviderCode provider, UUID afterId, int limit) {
				return real.findReconcilable(provider, afterId, limit);
			}

			@Override
			public boolean trialUsed(WorkspaceId workspaceId) {
				return real.trialUsed(workspaceId);
			}

			@Override
			public boolean addIfAbsent(Subscription subscription) {
				return real.addIfAbsent(subscription);
			}

			@Override
			public void save(Subscription subscription) {
				real.save(subscription);
			}

			@Override
			public List<Subscription> findDue(Instant now, int limit) {
				return real.findDue(now, limit);
			}
		};
	}

}
