package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.monetization.application.port.BillingProvider.ReturnUrls;
import com.smarthealthfinance.monetization.application.port.BillingSettings;
import org.springframework.stereotype.Service;

/**
 * Monta as URLs de volta do checkout e do portal a partir da configuração (ADR-0047 §5.3). Nunca vêm do browser:
 * assim não há redirecionamento aberto.
 */
@Service
public class BillingReturnUrls {

    /** O provedor troca este marcador pelo id da sessão ao redirecionar. */
    public static final String SESSION_PLACEHOLDER = "{CHECKOUT_SESSION_ID}";

    private final BillingSettings settings;

    public BillingReturnUrls(BillingSettings settings) {
        this.settings = settings;
    }

    /** {@code success}: a tela de retorno com {@code ?checkout={CHECKOUT_SESSION_ID}}; {@code cancel}: {@code ?checkout=canceled}. */
    public ReturnUrls checkout() {
        String base = returnPage();
        return new ReturnUrls(base + "?checkout=" + SESSION_PLACEHOLDER, base + "?checkout=canceled");
    }

    /** Para onde o portal de troca de cartão devolve a pessoa. */
    public String portal() {
        return returnPage();
    }

    private String returnPage() {
        String base = settings.appBaseUrl().strip();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String path = settings.returnPath().strip();
        return base + (path.startsWith("/") ? path : "/" + path);
    }
}
