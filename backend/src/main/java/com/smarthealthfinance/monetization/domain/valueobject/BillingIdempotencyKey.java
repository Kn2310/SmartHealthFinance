package com.smarthealthfinance.monetization.domain.valueobject;

import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import com.smarthealthfinance.shared.domain.InvalidValueException;

import java.util.regex.Pattern;

/**
 * O header {@code Idempotency-Key} das ações de cobrança, repassado ao provedor como chave de idempotência dele
 * (ADR-0047 §5). Opaco; o que vai ao provedor é a chave do chamador com o Workspace e a operação, para que a mesma
 * chave em outra operação ou em outro Workspace nunca colida.
 */
public final class BillingIdempotencyKey {

    public static final int MAX_LENGTH = 100;

    /** Caracteres não reservados de URI + ':' (UUIDs, ULIDs e prefixos como "web:..."). */
    private static final Pattern ALLOWED = Pattern.compile("[A-Za-z0-9._~:-]+");

    private BillingIdempotencyKey() {
    }

    /**
     * @param raw o header, nulo se não veio (a chave é opcional)
     * @return a chave que vai ao provedor, ou nulo se o chamador não mandou
     * @throws InvalidValueException chave vazia, longa demais ou com caracteres fora do permitido
     */
    public static String scoped(String raw, String operation, WorkspaceId workspaceId) {
        if (raw == null) {
            return null;
        }
        if (raw.isBlank()) {
            throw new InvalidValueException("Idempotency-Key", "REQUIRED");
        }
        if (raw.length() > MAX_LENGTH) {
            throw new InvalidValueException("Idempotency-Key", "TOO_LONG");
        }
        if (!ALLOWED.matcher(raw).matches()) {
            throw new InvalidValueException("Idempotency-Key", "INVALID_CHARACTERS");
        }
        return "shf:" + operation + ":" + workspaceId.value() + ":" + raw;
    }
}
