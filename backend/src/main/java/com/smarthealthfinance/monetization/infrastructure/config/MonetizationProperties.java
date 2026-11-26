package com.smarthealthfinance.monetization.infrastructure.config;

import com.smarthealthfinance.monetization.application.port.MonetizationSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuração do módulo de monetização (ADR-0046 §12). {@code enforcement=false} é a transição até a UI da Parte D:
 * o Workspace sem assinatura vigente recebe os entitlements do Plus.
 */
@ConfigurationProperties("shf.monetization")
public record MonetizationProperties(@DefaultValue("false") boolean enforcement) implements MonetizationSettings {
}
