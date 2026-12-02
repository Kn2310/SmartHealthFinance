package com.smarthealthfinance.monetization;

import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.Subscription;
import com.smarthealthfinance.monetization.domain.valueobject.SubscriptionId;
import com.smarthealthfinance.monetization.infrastructure.catalog.PlanCatalogLoader;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

/** Catálogo real ({@code plans-v1.json}) e assinaturas de exemplo para os testes do módulo. */
public final class MonetizationFixtures {

	public static final Instant T0 = Instant.parse("2026-11-26T12:00:00Z");

	public static final WorkspaceId WORKSPACE = new WorkspaceId(UUID.fromString("00000000-0000-7000-8000-000000000001"));

	public static final UserId USER = new UserId(UUID.fromString("00000000-0000-7000-8000-000000000002"));

	private MonetizationFixtures() {
	}

	public static PlanCatalog catalog() {
		return PlanCatalogLoader.load(JsonMapper.builder().build());
	}

	/** Trial do Plus de 10 dias começando em {@link #T0}. */
	public static Subscription trial() {
		return Subscription.startTrial(SubscriptionId.generate(T0), WORKSPACE, USER, Plan.PLUS, "plans-v1", 10, T0);
	}

}
