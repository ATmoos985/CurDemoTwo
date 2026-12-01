package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.slitting.HighsPatternEnumerator.EnumeratedPatterns;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class SlittingTailBandEnumerationTests {
    @Test
    void targetingMatchesFilteredSmallExhaustivePoolWithoutDuplicateAnchors() {
        int[] widths = {15, 25, 30, 40}, demand = {1, 1, 2, 1};
        var anchors = Set.of(30, 40);
        var main = enumerate(widths, demand, 100, 110);
        var reference = enumerate(widths, demand, 70, 95);
        var band = HighsPatternEnumerator.enumerateWithTailBand(main, 70, 100, 5, 6, 0, anchors, 0);
        Set<String> expected = new HashSet<>();
        for (int col = 0; col < reference.patternCount(); col++) {
            if (contains(reference, col, anchors)) expected.add(key(reference, col));
        }
        assertFalse(expected.isEmpty());
        Set<String> actual = new HashSet<>();
        for (int col = 0; col < band.patterns().patternCount(); col++) {
            if (col < main.patternCount()) {
                assertFalse(band.tailFlags()[col]);
                assertEquals(key(main, col), key(band.patterns(), col));
            } else {
                assertTrue(band.tailFlags()[col]);
                assertTrue(actual.add(key(band.patterns(), col)), "duplicate tail pattern");
            }
        }
        assertEquals(expected, actual);
        var noAnchors = HighsPatternEnumerator.enumerateWithTailBand(main, 70, 100, 5, 6, 0, Set.of(), 0);
        assertSame(main, noAnchors.patterns());
    }

    @Test
    void stopsAfterExactlyFiveThousandEligibleTailPatterns() {
        int[] widths = IntStream.rangeClosed(30, 99).toArray();
        int[] demand = new int[widths.length];
        Arrays.fill(demand, 10);
        var main = enumerate(widths, demand, 200, 200);
        var anchors = Set.of(31, 79);
        var band = HighsPatternEnumerator.enumerateWithTailBand(main, 145, 200, 5, 6, 0, anchors, 0);
        assertFalse(main.truncated());
        assertFalse(band.patterns().timedOut());
        assertEquals(main.patternCount() + 5000, band.patterns().patternCount());
        for (int col = main.patternCount(); col < band.patterns().patternCount(); col++) {
            assertTrue(band.tailFlags()[col]);
            assertTrue(contains(band.patterns(), col, anchors));
            assertTrue(band.patterns().rollWidths()[col] >= 145 && band.patterns().rollWidths()[col] < 200);
            assertEquals(0, (band.patterns().rollWidths()[col] - 145) % 5);
        }
    }

    @Test
    void expiredTailSearchKeepsMainPrefixAndReportsTimeout() {
        var main = enumerate(new int[]{20, 35}, new int[]{5, 3}, 100, 110);
        var band = HighsPatternEnumerator.enumerateWithTailBand(main, 80, 100, 5, 6, 0,
                Set.of(35), System.nanoTime() - 1);
        assertTrue(band.patterns().timedOut());
        assertEquals(main.patternCount(), band.patterns().patternCount());
        assertArrayEquals(main.rowVal(), band.patterns().rowVal());
    }

    @Test
    void interruptedOrTruncatedProbeCannotCertifyZeroOverBoundary() {
        List<SlittingProblem.Order> orders = IntStream.rangeClosed(40, 99)
                .mapToObj(w -> new SlittingProblem.Order("o" + w, w, 1000L, 1000, "A")).toList();
        var problem = new SlittingProblem("1", "mm", 750, 0, 0, 710, 720, 1, 0, "QUALITY", orders, 15);
        try (var prober = new SlittingWidthRangeProber()) {
            var result = prober.probe(problem, 600);
            assertFalse(result.complete());
            assertNull(result.currentMinWidthFeasible());
            assertNull(result.zeroOverMinWidthMm());
        }
    }

    @Test
    void defaultProbeOnlyRecommendsFloorsAcceptedByTheSolveContract() {
        var problem = new SlittingProblem("1", "mm", 2000, 0, 0, 1000, 2000, 1, 0, "QUALITY",
                List.of(new SlittingProblem.Order("narrow", 600, 1000L, 1, "A")), 15);
        try (var prober = new SlittingWidthRangeProber()) {
            assertThrows(IllegalArgumentException.class, () -> prober.probe(problem, 600));
            var result = prober.probe(problem, null);
            assertTrue(result.complete());
            assertEquals(Boolean.FALSE, result.currentMinWidthFeasible());
            assertNull(result.zeroOverMinWidthMm());
            assertTrue(result.recommendations().isEmpty());
        }
    }

    private static EnumeratedPatterns enumerate(int[] widths, int[] demand, int min, int max) {
        return HighsPatternEnumerator.enumerate(widths, demand, min, max, 5, 6, 0,
                false, HighsPatternEnumerator.DEFAULT_MAX_PATTERNS, 0);
    }

    private static boolean contains(EnumeratedPatterns p, int col, Set<Integer> widths) {
        for (int j = p.colPtr()[col]; j < p.colPtr()[col + 1]; j++) {
            if (widths.contains(p.widths()[p.rowIdx()[j]])) return true;
        }
        return false;
    }

    private static String key(EnumeratedPatterns p, int col) {
        StringBuilder key = new StringBuilder().append(p.rollWidths()[col]);
        for (int j = p.colPtr()[col]; j < p.colPtr()[col + 1]; j++) {
            key.append('/').append(p.rowIdx()[j]).append('=').append(p.rowVal()[j]);
        }
        return key.toString();
    }
}
