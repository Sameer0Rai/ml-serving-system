package com.gateway.app.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class ApiKeyHasher {

    private ApiKeyHasher() {}

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /** Constant-time comparison of two hex digests, to avoid leaking match progress via timing. */
    public static boolean matches(String candidateHashHex, String storedHashHex) {
        return MessageDigest.isEqual(
                candidateHashHex.getBytes(StandardCharsets.UTF_8),
                storedHashHex.getBytes(StandardCharsets.UTF_8));
    }
}
