package com.gateway.app.cache;

import com.gateway.app.auth.ApiKeyHasher;
import java.util.List;

/**
 * Cache key = SHA-256 of (resolved model alias, texts) -- keyed by the
 * *resolved* alias (not the caller's raw "model" field) so a request for
 * the bare family name and one pinned to its current default version hit
 * the same cache entry when they resolve to the same alias.
 */
public final class CacheKeyBuilder {

    // Unicode "start of heading" control char: won't collide with real input text.
    private static final char SEPARATOR = 0x0001;

    private CacheKeyBuilder() {}

    public static String build(String resolvedAlias, List<String> texts) {
        StringBuilder canonical = new StringBuilder(resolvedAlias).append(SEPARATOR);
        for (String text : texts) {
            canonical.append(text).append(SEPARATOR);
        }
        return "predict-cache:" + ApiKeyHasher.sha256Hex(canonical.toString());
    }
}
