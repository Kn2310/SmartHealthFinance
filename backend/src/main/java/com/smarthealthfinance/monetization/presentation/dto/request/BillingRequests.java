package com.smarthealthfinance.monetization.presentation.dto.request;

import com.smarthealthfinance.monetization.domain.enums.Plan;
import com.smarthealthfinance.shared.domain.InvalidValueException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

/** Corpos das ações de cobrança (ADR-0047 §5). O plano viaja como texto, como nas respostas. */
public final class BillingRequests {

    private BillingRequests() {
    }

    /** @param plan {@code PLUS} ou {@code PRO} */
    @Schema(name = "PlanChoiceRequest")
    public record PlanChoiceRequest(@NotBlank @Schema(allowableValues = {"PLUS", "PRO"}) String plan) {

        /** @throws InvalidValueException plano desconhecido; o Free não se compra */
        public Plan toPlan() {
            try {
                Plan parsed = Plan.valueOf(plan.strip().toUpperCase(java.util.Locale.ROOT));
                if (parsed == Plan.FREE) {
                    throw new InvalidValueException("plan", "NOT_PURCHASABLE");
                }
                return parsed;
            } catch (IllegalArgumentException e) {
                throw new InvalidValueException("plan", "INVALID");
            }
        }
    }
}
