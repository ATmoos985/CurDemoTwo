package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.contracts.slitting.*;
import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SlittingRangeProbeAndSoftFloorTests {
    private static SlittingProblem problem(int mother, int min, int max, int step, List<SlittingProblem.Order> orders) {
        return new SlittingProblem("1", "mm", mother, 100, 100, min, max, step, 30, "QUALITY", orders, 60);
    }

    private static List<SlittingProblem.Order> t9Orders() throws Exception {
        return Files.readAllLines(Path.of("src/test/resources/fixtures/slitting/t9-est188-86.csv"))
                .stream().skip(1).map(line -> {
                    String[] f = line.split(",");
                    return new SlittingProblem.Order(f[0], Integer.parseInt(f[1]), Long.parseLong(f[2]),
                            Integer.parseInt(f[3]), "不电晕/不涂布");
                }).toList();
    }

    @ParameterizedTest(name = "{0} orders / {1}")
    @CsvSource({
            "27, ortools-1d, 80, 94.16", "53, ortools-1d, 169, 95.26",
            "86, ortools-1d, 462, 95.19", "110, ortools-1d, 788, 95.56",
            "27, highs-1d, 80, 94.16", "53, highs-1d, 169, 95.26",
            "86, highs-1d, 462, 95.19", "110, highs-1d, 788, 95.56"
    })
    void industrialBaselines(int size, String key, int expectedRolls, double expectedYield) throws Exception {
        var p = switch (size) {
            case 27 -> problem(3580, 3300, 3380, 5, OrToolsLargeScalePerfTests.t61Orders27());
            case 53 -> problem(4600, 4300, 4400, 5, OrToolsLargeScalePerfTests.t29Djx188Orders53());
            case 86 -> problem(4600, 4300, 4400, 5, t9Orders());
            case 110 -> problem(4600, 4300, 4400, 5, OrToolsLargeScalePerfTests.t29Orders110());
            default -> throw new IllegalArgumentException("Unknown baseline " + size);
        };
        try (var primary = new LinearSlittingSolverEngine(); var secondary = new HighsSlittingSolverEngine()) {
            ISlittingSolverEngine engine = SlittingProblem.ENGINE_ORTOOLS.equals(key) ? primary : secondary;
            var result = engine.solve(p);
            SlittingValidation.validateResult(p, result);
            assertEquals("FEASIBLE", result.status());
            assertEquals(0, result.totalOverproduced());
            assertTrue(result.fulfillment().stream().allMatch(f -> f.missing() == 0));
            byte[] bytes = SlittingInternalJson.writeResult(result);
            var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            int cars = result.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
            double yield = 100.0 * result.pieceAreaMm2() / result.motherAreaMm2();
            var groups = result.sequenceGroupSummary();
            System.out.printf(Locale.ROOT, "M1 baseline %d %s %s rolls=%d yield=%.2f groups=%d odd=%d%n",
                    size, key, hash, cars, yield, groups.totalSequenceGroups(), groups.oddCarGroups());
            byte[] replay = SlittingInternalJson.writeResult(engine.solve(p));
            System.out.printf("M1 replay %d %s %s%n", size, key,
                    Arrays.equals(bytes, replay) ? "MATCH" : "DRIFT");
            // Full serialized results from clean 3a85419 builds; snapshots are runtime-specific.
            var golden = new Properties();
            try (var input = Files.newBufferedReader(Path.of("src/test/resources/fixtures/slitting/baseline-3a85419.properties"))) {
                golden.load(input);
            }
            String osName = System.getProperty("os.name", "");
            String osArch = System.getProperty("os.arch", "");
            String expectedHash = expectedBaselineHash(golden, size, key, result.engineVersion(), osName, osArch);
            assertAll(() -> assertEquals(expectedRolls, cars), () -> assertEquals(expectedYield, yield, 0.005),
                    () -> assertEquals(expectedHash, hash, "Changed from 3a85419: "
                            + osName + "/" + osArch + "/" + result.engineVersion()),
                    () -> assertArrayEquals(bytes, replay));
        }
    }

    static String expectedBaselineHash(Properties golden, int size, String engine, String engineVersion,
                                       String osName, String osArch) {
        String key = size + "." + engine;
        String os = osName.toLowerCase(Locale.ROOT);
        boolean macArm = (os.startsWith("mac") || os.equals("darwin"))
                && (osArch.equalsIgnoreCase("aarch64") || osArch.equalsIgnoreCase("arm64"));
        if (macArm) {
            // Select by the actual result backend, not availability, environment variables or the hash itself.
            key = "macos-aarch64." + engineVersion + "." + key;
        }
        String expected = golden.getProperty(key);
        assertNotNull(expected, "Missing 3a85419 snapshot: " + key
                + "; reproduce the reference commit in this runtime before adding a baseline");
        return expected;
    }

    @Test void validatesSoftBandAndCountsTailRepetitionsIndependently() {
        var p = problem(4600, 4350, 4400, 5, List.of(new SlittingProblem.Order("A", 4200, 1000, 3, "A")));
        for (var invalid : List.of(p.withSoftFloor(4199, 2), p.withSoftFloor(4400, 2),
                p.withSoftFloor(0, 2), p.withSoftFloor(4200, 21), p.withSoftFloor(4200, -1))) {
            assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(invalid));
        }
        var pattern = new SlittingResult.Pattern("P1", 4200, 4200, 1000, "A", 3,
                List.of(new SlittingResult.Station(4200, 1)), List.of(new SlittingResult.Allocation("A", 3)));
        var result = new SlittingResult("1", "mm", "test", "1", "FEASIBLE", false, List.of(pattern),
                List.of(new SlittingResult.Fulfillment("A", 3, 3, 0, 0)), 12600000, 13800000, 13200000, 0);
        var permitted = p.withSoftFloor(4200, 3);
        var summary = new SlittingResult.RangeAdaptationSummary(4350, 4200, 4200, 3, 1, List.of(4200));
        var reported = result.withRangeAdaptation(summary);
        SlittingValidation.validateResult(permitted, reported);
        assertEquals(reported, SlittingInternalJson.readResult(SlittingInternalJson.writeResult(reported)));
        var falseSummary = new SlittingResult.RangeAdaptationSummary(4350, 4350, 4200, 0, 0, List.of());
        assertThrows(SlittingValidation.ValidationException.class,
                () -> SlittingValidation.validateResult(permitted, result.withRangeAdaptation(falseSummary)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateResult(p.withSoftFloor(4200, null), result));
        assertEquals(p.withSoftFloor(4200, null), SlittingInternalJson.readProblem(SlittingInternalJson.writeProblem(p.withSoftFloor(4200, null))));
    }

    @Test void criticalWidthIsHighestAlignedFeasibleRelaxation() {
        var p = problem(4600, 4350, 4400, 5, List.of(new SlittingProblem.Order("tail", 4200, 1000, 1, "A"),
                new SlittingProblem.Order("main", 4350, 1000, 9, "A")));
        try (var probe = new SlittingWidthRangeProber()) {
            var res = probe.probe(p, 4150);
            assertEquals(false, res.currentMinWidthFeasible());
            assertEquals(4200, res.zeroOverMinWidthMm());
            assertTrue(res.bottleneckWidths().contains(4200));
        }
        var soft = p.withSoftFloor(4200, 1);
        try (var primary = new LinearSlittingSolverEngine(); var secondary = new HighsSlittingSolverEngine()) {
            for (var engine : List.<ISlittingSolverEngine>of(primary, secondary)) {
                var r = engine.solve(soft);
                SlittingValidation.validateResult(soft, r);
                assertEquals(1, r.rangeAdaptation().tailRollCount());
                assertEquals(1, r.rangeAdaptation().tailPatternCount());
                assertTrue(r.fulfillment().stream().allMatch(f -> f.missing() == 0 && f.overproduced() == 0));
            }
        }
    }

    @Test void tailBudgetIsSharedAcrossProcessGroups() {
        var p = new SlittingProblem("1", "mm", 100, 0, 0, 100, 100, 5, 0, "QUALITY", List.of(
                new SlittingProblem.Order("A35", 35, 1000, 2, "A"),
                new SlittingProblem.Order("A50", 50, 1000, 2, "A"),
                new SlittingProblem.Order("B35", 35, 2000, 2, "B"),
                new SlittingProblem.Order("B50", 50, 2000, 2, "B")), 15);
        try (var solver = new OrToolsHsSprSubSolver()) {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
            assertNull(SoftFloorSlittingPlanner.solve(p.withSoftFloor(70, 1), solver, deadline));
            var plan = SoftFloorSlittingPlanner.solve(p.withSoftFloor(70, 2), solver, deadline);
            assertNotNull(plan);
            assertEquals(2, plan.patterns().size());
            for (var group : plan.patterns()) {
                assertEquals(1, group.stream().filter(pattern -> pattern.rollWidthMm() == 70)
                        .mapToInt(SlittingResult.Pattern::repetitions).sum());
            }
        }
    }

    @Test void zeroTailMatchesStrictSequenceOnOrTools() {
        try (var engine = new LinearSlittingSolverEngine()) {
            verifyTight53OrderRange(engine);
        }
    }

    @Test void zeroTailMatchesStrictSequenceOnHighs() {
        try (var engine = new HighsSlittingSolverEngine()) {
            verifyTight53OrderRange(engine);
        }
    }

    private static void verifyTight53OrderRange(ISlittingSolverEngine engine) {
        var p = problem(4600, 4350, 4400, 5, OrToolsLargeScalePerfTests.t29Djx188Orders53()).withSoftFloor(4200, 2);
        String key = engine.getEngineType();
        var req = p.withEngine(key);
        RangeProbeResult advice;
        try (var probe = new SlittingWidthRangeProber()) {
            probe.warmUp();
            long start = System.nanoTime();
            advice = probe.probe(req, 4200);
            long elapsed = System.nanoTime() - start;
            System.out.printf("M1 probe %s %.1f ms critical=%s bottlenecks=%s%n", key, elapsed / 1e6,
                    advice.zeroOverMinWidthMm(), advice.bottleneckWidths());
            assertTrue(elapsed < 1500000000L);
        }
        assertEquals(4350, advice.zeroOverMinWidthMm());
        assertFalse(advice.bottleneckWidths().isEmpty());
        var result = engine.solve(req);
        SlittingValidation.validateResult(req, result);
        assertTrue(result.fulfillment().stream().allMatch(f -> f.missing() == 0 && f.overproduced() == 0));
        int rolls = result.patterns().stream().mapToInt(SlittingResult.Pattern::repetitions).sum();
        var adaptation = result.rangeAdaptation();
        assertEquals(0, adaptation.tailRollCount());
        assertEquals(0, adaptation.tailPatternCount());
        assertEquals(4350, adaptation.effectiveMinWidthMm());
        assertEquals(new HashSet<>(advice.bottleneckWidths()), new HashSet<>(adaptation.bottleneckWidths()));

        var strictRequest = req.withSoftFloor(null, null);
        var strict = engine.solve(strictRequest);
        SlittingValidation.validateResult(strictRequest, strict);
        assertEquals(169, rolls);
        assertNotNull(strict.sequenceGroupSummary());
        System.out.printf("M1 zero-tail %s rolls=%d strictGroups=%d softGroups=%d bottlenecks=%s%n",
                key, rolls, strict.sequenceGroupSummary().totalSequenceGroups(),
                result.sequenceGroupSummary().totalSequenceGroups(), adaptation.bottleneckWidths());
        assertEquals(strict.sequenceGroupSummary(), result.sequenceGroupSummary());
        assertEquals(strict.patterns(), result.patterns(), "Patterns include per-roll order sequences");
        assertEquals(result, engine.solve(req));
    }
}
