package com.smarthealthfinance.monetization.infrastructure.billing;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Assinatura de webhook no formato do cabeçalho {@code Stripe-Signature}: {@code t=<epoch>,v1=<hex>}, com o HMAC-SHA256
 * de {@code "<epoch>.<corpo>"}. Usada pelo adapter simulado, que assina e verifica do mesmo jeito que a Stripe; o adapter
 * da Stripe usa o verificador do SDK. Comparação em tempo constante e tolerância contra replay.
 */
public final class WebhookSignature {

    private static final String ALGORITHM = "HmacSHA256";

    private WebhookSignature() {
    }

    public static String sign(String secret, Instant timestamp, byte[] payload) {
        long epoch = timestamp.getEpochSecond();
        return "t=" + epoch + ",v1=" + hmacHex(secret, epoch, payload);
    }

    /**
     * @return true se o cabeçalho tem um {@code v1} válido para o corpo e o timestamp está dentro da tolerância de
     *         {@code now}
     */
    public static boolean verify(String header, byte[] payload, String secret, Instant now, Duration tolerance) {
        if (header == null || header.isBlank() || secret == null || secret.isBlank()) {
            return false;
        }
        Long epoch = null;
        List<String> signatures = new java.util.ArrayList<>();
        for (String part : header.split(",")) {
            String[] pair = part.trim().split("=", 2);
            if (pair.length != 2) {
                continue;
            }
            if (pair[0].equals("t")) {
                try {
                    epoch = Long.parseLong(pair[1]);
                } catch (NumberFormatException e) {
                    return false;
                }
            } else if (pair[0].equals("v1")) {
                signatures.add(pair[1]);
            }
        }
        if (epoch == null || signatures.isEmpty()) {
            return false;
        }
        if (Math.abs(now.getEpochSecond() - epoch) > tolerance.getSeconds()) {
            return false;
        }
        byte[] expected = hmacHex(secret, epoch, payload).getBytes(StandardCharsets.UTF_8);
        for (String candidate : signatures) {
            if (MessageDigest.isEqual(expected, candidate.getBytes(StandardCharsets.UTF_8))) {
                return true;
            }
        }
        return false;
    }

    private static String hmacHex(String secret, long epoch, byte[] payload) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            mac.update((epoch + ".").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(payload));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }
}
