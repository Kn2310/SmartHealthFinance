package com.smarthealthfinance.monetization.infrastructure.config;

import com.smarthealthfinance.monetization.domain.model.PlanCatalog;
import com.smarthealthfinance.monetization.infrastructure.catalog.PlanCatalogLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** Carrega o catálogo no boot (ADR-0046 §3): um catálogo inválido impede a API de subir. */
@Configuration
class MonetizationConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MonetizationConfiguration.class);

    @Bean
    PlanCatalog planCatalog(JsonMapper json, MonetizationProperties properties) {
        PlanCatalog catalog = PlanCatalogLoader.load(json);
        log.info("Plan catalog loaded version={} provisional={} enforcement={}", catalog.version(),
                catalog.provisional(), properties.enforcement());
        return catalog;
    }
}
