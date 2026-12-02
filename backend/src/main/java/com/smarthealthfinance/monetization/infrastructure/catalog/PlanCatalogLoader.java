package com.smarthealthfinance.monetization.infrastructure.catalog;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.domain.model.PlanSpec;
import com.smarthealthfinance.monetization.domain.valueobject.CopilotAllowance;
import com.smarthealthfinance.monetization.domain.valueobject.InsightsAllowance;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Lê e valida o catálogo versionado de {@code resources/monetization} (ADR-0046 §3). Chave desconhecida, tipo errado,
 * inteiro negativo ou preço fora de "decimal com 2 casas" impede a API de subir, sem ecoar o conteúdo. Preço é lido do
 * texto para {@link BigDecimal}, nunca por ponto flutuante.
 */
public final class PlanCatalogLoader {

    public static final String RESOURCE = "monetization/plans-v1.json";

    private static final Pattern PRICE = Pattern.compile("\\d{1,13}\\.\\d{2}");
    private static final Set<String> ROOT_KEYS = Set.of("version", "provisional", "currency", "plans");
    private static final Set<String> PLAN_KEYS = Set.of("price", "trialDays", "copilot", "insights", "openFinance");
    private static final Set<String> COPILOT_KEYS = Set.of("dailyQuestions", "monthlyQuestions", "monthlyInputTokens",
            "ratePerMinute");
    private static final Set<String> INSIGHTS_KEYS = Set.of("full", "visibleLimit", "riskAlertBonus");

    private PlanCatalogLoader() {
    }

    public static PlanCatalog load(JsonMapper json) {
        return load(json, RESOURCE);
    }

    public static PlanCatalog load(JsonMapper json, String resource) {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return parse(json.readTree(in));
        } catch (IOException e) {
            throw new IllegalStateException("Plan catalog missing or unreadable: " + resource, e);
        }
    }

    /** @throws IllegalStateException catálogo inválido */
    public static PlanCatalog parse(JsonNode root) {
        try {
            JsonNode object = object(root, "catalog");
            onlyKeys(object, ROOT_KEYS, "catalog");
            String version = text(object, "version");
            boolean provisional = bool(object, "provisional");
            String currency = text(object, "currency");

            JsonNode plans = object(object.get("plans"), "plans");
            onlyKeys(plans, Set.of("FREE", "PLUS", "PRO"), "plans");
            List<PlanSpec> specs = new ArrayList<>();
            for (Plan plan : Plan.values()) {
                specs.add(spec(plan, object(plans.get(plan.name()), plan.name())));
            }
            return new PlanCatalog(version, provisional, currency, specs);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Invalid plan catalog: " + e.getMessage(), e);
        }
    }

    private static PlanSpec spec(Plan plan, JsonNode node) {
        onlyKeys(node, PLAN_KEYS, plan.name());
        String price = text(node, "price");
        if (!PRICE.matcher(price).matches()) {
            throw new IllegalArgumentException(plan + ".price must be a decimal with 2 places");
        }
        JsonNode copilotNode = node.get("copilot");
        CopilotAllowance copilot = null;
        if (copilotNode != null && !copilotNode.isNull()) {
            onlyKeys(copilotNode, COPILOT_KEYS, plan + ".copilot");
            copilot = new CopilotAllowance(
                    (int) integer(copilotNode, "dailyQuestions", plan + ".copilot", Integer.MAX_VALUE),
                    (int) integer(copilotNode, "monthlyQuestions", plan + ".copilot", Integer.MAX_VALUE),
                    integer(copilotNode, "monthlyInputTokens", plan + ".copilot", Long.MAX_VALUE),
                    (int) integer(copilotNode, "ratePerMinute", plan + ".copilot", 600));
        }
        JsonNode insightsNode = object(node.get("insights"), plan + ".insights");
        onlyKeys(insightsNode, INSIGHTS_KEYS, plan + ".insights");
        InsightsAllowance insights = bool(insightsNode, "full") ? InsightsAllowance.unlimited()
                : InsightsAllowance.limited((int) integer(insightsNode, "visibleLimit", plan + ".insights", 1000),
                        (int) integer(insightsNode, "riskAlertBonus", plan + ".insights", 1000));
        Integer trialDays = node.has("trialDays")
                ? (int) integer(node, "trialDays", plan.name(), 365) : null;
        return new PlanSpec(plan, new BigDecimal(price), copilot, insights, bool(node, "openFinance"), trialDays);
    }

    private static JsonNode object(JsonNode node, String name) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException(name + " must be an object");
        }
        return node;
    }

    private static void onlyKeys(JsonNode node, Set<String> allowed, String name) {
        for (Map.Entry<String, JsonNode> property : node.properties()) {
            if (!allowed.contains(property.getKey())) {
                throw new IllegalArgumentException(name + " has an unknown key");
            }
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString() || value.stringValue().isBlank()) {
            throw new IllegalArgumentException(field + " must be a non-blank string");
        }
        return value.stringValue();
    }

    private static boolean bool(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isBoolean()) {
            throw new IllegalArgumentException(field + " must be a boolean");
        }
        return value.booleanValue();
    }

    private static long integer(JsonNode node, String field, String owner, long max) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new IllegalArgumentException(owner + "." + field + " must be an integer");
        }
        long number = value.longValue();
        if (number < 0 || number > max) {
            throw new IllegalArgumentException(owner + "." + field + " is out of range");
        }
        return number;
    }
}
