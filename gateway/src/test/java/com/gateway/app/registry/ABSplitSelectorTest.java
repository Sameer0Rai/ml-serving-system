package com.gateway.app.registry;

import static org.assertj.core.api.Assertions.assertThat;

import com.gateway.app.entity.ModelVersion;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class ABSplitSelectorTest {

    @Test
    void sameTenantAlwaysGetsTheSameCandidate() {
        List<ModelVersion> candidates = List.of(version("a", 50), version("b", 50));

        String first = ABSplitSelector.choose(candidates, 12345L).alias();
        String second = ABSplitSelector.choose(candidates, 12345L).alias();

        assertThat(second).isEqualTo(first);
    }

    @Test
    void differentTenantsCanLandOnDifferentCandidates() {
        List<ModelVersion> candidates = List.of(version("a", 50), version("b", 50));

        var aliasesSeen =
                LongStream.range(0, 200)
                        .mapToObj(tenantId -> ABSplitSelector.choose(candidates, tenantId).alias())
                        .collect(Collectors.toSet());

        assertThat(aliasesSeen).containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void splitApproximatesTheConfiguredWeightsOverManyTenants() {
        // 90/10 split -- over 2000 tenants, the minority candidate should
        // land somewhere in a generous band around 10% (not exact, since
        // this is a hash-bucket split, not literal round-robin) but should
        // be nowhere near a 50/50 or all-or-nothing outcome.
        List<ModelVersion> candidates = List.of(version("majority", 90), version("minority", 10));

        Map<String, Long> counts =
                LongStream.range(0, 2000)
                        .mapToObj(tenantId -> ABSplitSelector.choose(candidates, tenantId).alias())
                        .collect(Collectors.groupingBy(alias -> alias, Collectors.counting()));

        double minorityShare = counts.getOrDefault("minority", 0L) / 2000.0;
        assertThat(minorityShare).isBetween(0.05, 0.16);
    }

    @Test
    void aSingleCandidateIsAlwaysReturnedRegardlessOfTenant() {
        List<ModelVersion> candidates = List.of(version("only", 100));

        assertThat(ABSplitSelector.choose(candidates, 1L).alias()).isEqualTo("only");
        assertThat(ABSplitSelector.choose(candidates, 999999L).alias()).isEqualTo("only");
    }

    @Test
    void fallsBackDeterministicallyWhenAllWeightsAreNonPositive() {
        List<ModelVersion> candidates = List.of(version("a", 0), version("b", 0));

        assertThat(ABSplitSelector.choose(candidates, 1L).alias()).isEqualTo("a");
        assertThat(ABSplitSelector.choose(candidates, 999999L).alias()).isEqualTo("a");
    }

    @Test
    void nullTenantIdDoesNotThrow() {
        List<ModelVersion> candidates = List.of(version("a", 50), version("b", 50));

        assertThat(ABSplitSelector.choose(candidates, null)).isNotNull();
    }

    private static ModelVersion version(String alias, int weight) {
        return new ModelVersion(1L, alias, "family", "fast-path", "active", false, weight, Instant.now());
    }
}
