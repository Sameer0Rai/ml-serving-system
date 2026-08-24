package com.gateway.app.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CacheKeyBuilderTest {

    @Test
    void sameAliasAndTextsProduceTheSameKey() {
        String key1 = CacheKeyBuilder.build("banking77-intent-v1", List.of("I lost my card"));
        String key2 = CacheKeyBuilder.build("banking77-intent-v1", List.of("I lost my card"));

        assertThat(key1).isEqualTo(key2);
    }

    @Test
    void keyIsScopedToTheResolvedAliasNotJustTheTexts() {
        // This is the whole point of keying on the *resolved* alias: a
        // family-default request and a version-pinned request that resolve
        // to different versions must never share a cache entry.
        String key1 = CacheKeyBuilder.build("banking77-intent-v1", List.of("I lost my card"));
        String key2 = CacheKeyBuilder.build("banking77-intent-v2", List.of("I lost my card"));

        assertThat(key1).isNotEqualTo(key2);
    }

    @Test
    void differentTextsProduceDifferentKeys() {
        String key1 = CacheKeyBuilder.build("banking77-intent-v1", List.of("I lost my card"));
        String key2 = CacheKeyBuilder.build("banking77-intent-v1", List.of("Where is my refund?"));

        assertThat(key1).isNotEqualTo(key2);
    }

    @Test
    void textOrderMatters() {
        String key1 = CacheKeyBuilder.build("banking77-intent-v1", List.of("a", "b"));
        String key2 = CacheKeyBuilder.build("banking77-intent-v1", List.of("b", "a"));

        assertThat(key1).isNotEqualTo(key2);
    }

    @Test
    void keyHasTheExpectedPrefixAndShape() {
        String key = CacheKeyBuilder.build("banking77-intent-v1", List.of("I lost my card"));

        assertThat(key).startsWith("predict-cache:");
        assertThat(key.substring("predict-cache:".length())).hasSize(64).matches("[0-9a-f]{64}");
    }
}
