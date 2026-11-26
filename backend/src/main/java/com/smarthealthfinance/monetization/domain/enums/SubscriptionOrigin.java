package com.smarthealthfinance.monetization.domain.enums;

/** Como a assinatura nasceu (ADR-0046 §4). Imutável: é ela que garante um trial por Workspace. */
public enum SubscriptionOrigin {
    TRIAL,
    PROVIDER,
    SUPPORT
}
