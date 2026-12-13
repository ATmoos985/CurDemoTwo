package com.example.cutdemotwo.algorithm.slitting;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class SlittingBaselineSelectionTests {
    private static Properties snapshots() throws Exception {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(
                "src/test/resources/fixtures/slitting/baseline-3a85419.properties"))) {
            properties.load(reader);
        }
        return properties;
    }

    @ParameterizedTest
    @CsvSource({"Mac OS X, aarch64", "macOS, arm64", "Darwin, aarch64"})
    void macArmSelectsReferenceBuildForActualBackend(String os, String arch) throws Exception {
        var golden = snapshots();
        assertEquals("25527a29d1bf35df08e86d91271fdae7dc5c59b17176faa4dc936d5ededf655b",
                SlittingRangeProbeAndSoftFloorTests.expectedBaselineHash(
                        golden, 53, "ortools-1d", "newsolver-ortools-9.10", os, arch));
        assertEquals("392469fcba90bb46949a6fbed726df78846ad9feb9c933a40fe2cc37419ddd58",
                SlittingRangeProbeAndSoftFloorTests.expectedBaselineHash(
                        golden, 53, "highs-1d", "highs-exact-v2-highs-native", os, arch));
    }

    @ParameterizedTest
    @CsvSource({"Windows 11, amd64", "Linux, amd64", "Mac OS X, x86_64"})
    void otherRuntimesRetainOriginalStrictBaseline(String os, String arch) throws Exception {
        var golden = snapshots();
        assertEquals("89d5428114128680742cf9156ef0854c6000492989b6c6be012a00d1b4a39125",
                SlittingRangeProbeAndSoftFloorTests.expectedBaselineHash(
                        golden, 53, "ortools-1d", "newsolver-ortools-9.10", os, arch));
        assertEquals("4258c8b9058cd05edb6e9a2eeacdfb36660eb293ae71f075c7c4060617fbbf07",
                SlittingRangeProbeAndSoftFloorTests.expectedBaselineHash(
                        golden, 53, "highs-1d", "highs-exact-v2-highs-scipy", os, arch));
    }

    @ParameterizedTest
    @CsvSource({"highs-exact-v2-highs-scipy", "highs-exact-v3-highs-native", "constrained-fallback"})
    void unrecordedMacBackendCannotUseNativeOrLegacySnapshot(String engineVersion) throws Exception {
        var golden = snapshots();
        var failure = assertThrows(AssertionError.class, () ->
                SlittingRangeProbeAndSoftFloorTests.expectedBaselineHash(
                        golden, 53, "highs-1d", engineVersion, "Mac OS X", "aarch64"));
        assertTrue(failure.getMessage().contains("Missing 3a85419 snapshot"));
    }

    @Test
    void missingMacEntryDoesNotFallBackToLegacySnapshot() throws Exception {
        var golden = snapshots();
        golden.remove("macos-aarch64.newsolver-ortools-9.10.27.ortools-1d");
        // This case has the same hash on both platforms: fallback would silently hide a missing snapshot.
        assertNotNull(golden.getProperty("27.ortools-1d"));
        assertThrows(AssertionError.class, () ->
                SlittingRangeProbeAndSoftFloorTests.expectedBaselineHash(
                        golden, 27, "ortools-1d", "newsolver-ortools-9.10", "Mac OS X", "aarch64"));
    }
}
