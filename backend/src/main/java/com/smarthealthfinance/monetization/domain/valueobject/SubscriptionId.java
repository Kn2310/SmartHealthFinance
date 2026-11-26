package com.smarthealthfinance.monetization.domain.valueobject;

import com.smarthealthfinance.shared.domain.UuidV7;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record SubscriptionId(UUID value) {

    public SubscriptionId {
        Objects.requireNonNull(value, "value");
    }

    public static SubscriptionId generate(Instant now) {
        return new SubscriptionId(UuidV7.generate(now));
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
