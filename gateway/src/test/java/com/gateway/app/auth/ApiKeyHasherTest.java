package com.gateway.app.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ApiKeyHasherTest {

    @Test
    void sha256HexIsDeterministic() {
        String hash1 = ApiKeyHasher.sha256Hex("gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401");
        String hash2 = ApiKeyHasher.sha256Hex("gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401");

        assertThat(hash1).isEqualTo(hash2);
        assertThat(hash1).hasSize(64); // SHA-256 -> 32 bytes -> 64 hex chars
        assertThat(hash1).matches("[0-9a-f]{64}");
    }

    @Test
    void sha256HexDiffersForDifferentInput() {
        String hash1 = ApiKeyHasher.sha256Hex("gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401");
        String hash2 = ApiKeyHasher.sha256Hex("gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f402");

        assertThat(hash1).isNotEqualTo(hash2);
    }

    @Test
    void matchesReturnsTrueForEqualHashes() {
        String hash = ApiKeyHasher.sha256Hex("some-api-key");

        assertThat(ApiKeyHasher.matches(hash, hash)).isTrue();
    }

    @Test
    void matchesReturnsFalseForDifferentHashes() {
        String hashA = ApiKeyHasher.sha256Hex("key-a");
        String hashB = ApiKeyHasher.sha256Hex("key-b");

        assertThat(ApiKeyHasher.matches(hashA, hashB)).isFalse();
    }
}
