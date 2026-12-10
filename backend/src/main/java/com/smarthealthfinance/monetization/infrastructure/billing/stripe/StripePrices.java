package com.smarthealthfinance.monetization.infrastructure.billing.stripe;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.stripe.exception.StripeException;
import com.stripe.model.Price;
import com.stripe.StripeClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * Os Prices da Stripe de cada plano pago (ADR-0047 §4.2), vindos da configuração. Na subida e antes de cobrar, cada um
 * é comparado com o catálogo: valor, moeda BRL e intervalo mensal. Divergiu, o checkout e a troca de plano ficam
 * fechados: o app nunca cobra um preço diferente do catálogo. Os logs só levam o plano e o motivo, nunca o id do Price.
 */
final class StripePrices {

    private static final Logger log = LoggerFactory.getLogger(StripePrices.class);

    private final Map<Plan, String> priceByPlan = new EnumMap<>(Plan.class);

    StripePrices(String pricePlus, String pricePro) {
        if (pricePlus != null && !pricePlus.isBlank()) {
            priceByPlan.put(Plan.PLUS, pricePlus.strip());
        }
        if (pricePro != null && !pricePro.isBlank()) {
            priceByPlan.put(Plan.PRO, pricePro.strip());
        }
    }

    /** @throws IllegalStateException o plano não tem Price configurado */
    String priceOf(Plan plan) {
        String price = priceByPlan.get(plan);
        if (price == null) {
            throw new IllegalStateException("no price configured for " + plan);
        }
        return price;
    }

    Optional<Plan> planOf(String priceId) {
        return priceByPlan.entrySet().stream().filter(entry -> entry.getValue().equals(priceId))
                .map(Map.Entry::getKey).findFirst();
    }

    /**
     * Confere os dois Prices com o catálogo.
     *
     * @return true se ambos conferem
     * @throws StripeException a Stripe não respondeu (não é divergência: tenta de novo depois)
     */
    boolean matchesCatalog(StripeClient client, PlanCatalog catalog) throws StripeException {
        boolean valid = true;
        for (Plan plan : new Plan[] {Plan.PLUS, Plan.PRO}) {
            String priceId = priceByPlan.get(plan);
            if (priceId == null) {
                log.error("Stripe price not configured plan={}", plan);
                valid = false;
                continue;
            }
            Price price = client.v1().prices().retrieve(priceId);
            String problem = problem(price, catalog.spec(plan).price());
            if (problem != null) {
                log.error("Stripe price does not match the catalog plan={} reason={}", plan, problem);
                valid = false;
            }
        }
        return valid;
    }

    private static String problem(Price price, BigDecimal catalogPrice) {
        if (!Boolean.TRUE.equals(price.getActive())) {
            return "INACTIVE";
        }
        if (Boolean.TRUE.equals(price.getLivemode())) {
            return "LIVEMODE";
        }
        if (!"recurring".equals(price.getType()) || price.getRecurring() == null
                || !"month".equals(price.getRecurring().getInterval())
                || !Long.valueOf(1).equals(price.getRecurring().getIntervalCount())) {
            return "NOT_MONTHLY";
        }
        if (!"brl".equalsIgnoreCase(price.getCurrency())) {
            return "CURRENCY";
        }
        if (price.getUnitAmount() == null
                || BigDecimal.valueOf(price.getUnitAmount(), 2).compareTo(catalogPrice) != 0) {
            return "AMOUNT";
        }
        return null;
    }
}
