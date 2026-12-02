package com.smarthealthfinance.monetization.presentation.handler;

import com.smarthealthfinance.monetization.application.exception.TrialNotAvailableException;
import com.smarthealthfinance.shared.domain.EntitlementRequiredException;
import com.smarthealthfinance.shared.presentation.error.ApiError;
import com.smarthealthfinance.shared.presentation.error.ApiErrors;
import com.smarthealthfinance.shared.presentation.error.ErrorCode;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;

/** Erros da monetização no contrato {@link ApiError}: só códigos, nunca dado da pessoa (ADR-0046 §5, §8, §9). */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class MonetizationExceptionHandler {

    @ExceptionHandler(TrialNotAvailableException.class)
    ResponseEntity<ApiError> trialNotAvailable() {
        ErrorCode code = ErrorCode.TRIAL_NOT_AVAILABLE;
        return ResponseEntity.status(code.status()).body(ApiErrors.of(code));
    }

    /** {@code details}: {@code entitlement} e {@code requiredPlan}, cada um como campo e código. */
    @ExceptionHandler(EntitlementRequiredException.class)
    ResponseEntity<ApiError> entitlementRequired(EntitlementRequiredException e) {
        ErrorCode code = ErrorCode.ENTITLEMENT_REQUIRED;
        return ResponseEntity.status(code.status()).body(ApiErrors.of(code, code.defaultMessage(), List.of(
                new ApiError.Detail("entitlement", e.entitlement(), "Recurso do plano."),
                new ApiError.Detail("requiredPlan", e.requiredPlan(), "Plano que inclui o recurso."))));
    }
}
