package com.gateway.app.adminapi;

import java.security.SecureRandom;
import java.util.HexFormat;

/** Generates plaintext API keys for the admin API -- mirrors the shape of the seeded demo keys ("gw_..."). */
final class ApiKeyGenerator {

    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeyGenerator() {}

    static String generate() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return "gw_" + HexFormat.of().formatHex(bytes);
    }
}
