package com.gateway.app.registry;

import com.gateway.app.entity.ModelVersion;
import java.util.Comparator;
import java.util.List;

/**
 * Weighted, tenant-sticky selection among a family's "active" versions --
 * "consistent hash on tenant ID" per docs/PLAN.md. Deterministic: the same
 * tenant always lands on the same version for a given family (as long as
 * the candidate set itself doesn't change), and in aggregate across many
 * tenants the observed split approaches each version's weight proportion.
 */
final class ABSplitSelector {

    private ABSplitSelector() {}

    static ModelVersion choose(List<ModelVersion> candidates, Long tenantId) {
        List<ModelVersion> sorted =
                candidates.stream().sorted(Comparator.comparing(ModelVersion::alias)).toList();
        int totalWeight = sorted.stream().mapToInt(ModelVersion::weight).sum();
        if (totalWeight <= 0) {
            // Misconfigured (every candidate has weight <= 0) -- fall back
            // deterministically rather than dividing by zero.
            return sorted.get(0);
        }

        long mixed = mix64(tenantId == null ? 0L : tenantId);
        long bucket = Math.floorMod(mixed, (long) totalWeight);

        int cumulative = 0;
        for (ModelVersion candidate : sorted) {
            cumulative += candidate.weight();
            if (bucket < cumulative) {
                return candidate;
            }
        }
        return sorted.get(sorted.size() - 1); // unreachable given the loop invariant above
    }

    /**
     * splitmix64 -- a fast, well-distributed 64-bit mix. Plain
     * Long.hashCode() XORs the high/low 32 bits together, which collapses
     * sequential BIGSERIAL tenant IDs (1, 2, 3, ...) into a tiny,
     * poorly-spread range and would badly skew the split.
     */
    private static long mix64(long x) {
        x += 0x9E3779B97F4A7C15L;
        x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
        x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
        return x ^ (x >>> 31);
    }
}
