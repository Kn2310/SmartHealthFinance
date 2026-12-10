package com.smarthealthfinance.monetization.domain.enums;

/** Estado de um webhook gravado para processar depois (ADR-0047 §6.3). {@code FAILED} é alerta (Parte E). */
public enum WebhookEventStatus {
    PENDING,
    PROCESSED,
    IGNORED,
    FAILED
}
