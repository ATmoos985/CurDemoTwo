package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 一维分切“刀型内条序重排（Viterbi 精确 DP）+ 车次排序 + 开放栈最小化（MOSP）”联合优化测试。
 */
class SlittingKnifeStripAndMospTests {

    private static SlittingResult.Pattern pattern(String id, int rollW, List<SlittingResult.Station> stations,
                                                  List<SlittingResult.Allocation> allocs) {
        int patW = stations.stream().mapToInt(s -> s.widthMm() * s.countPerRepetition()).sum();
        return new SlittingResult.Pattern(id, rollW, patW, 1000L, "不电晕/不涂布", 1, stations, allocs);
    }

    @Test
    void viterbiStripReorderingStrictlyReducesKnifeChangesOverFixedAscending() {
        // PAT-1: [100, 200, 300] (asc knives: 100, 300, 600)
        // PAT-2: [300, 100, 200] -> asc knives: 100, 300, 600? Let's craft distinct complementary widths:
        // PAT-1: widths {200, 400} -> asc [200, 400] (knives: 200, 600); desc [400, 200] (knives: 400, 600)
        // PAT-2: widths {400, 100, 100} -> asc [100, 100, 400] (knives: 100, 200, 600); desc [400, 100, 100] (knives: 400, 500, 600)
        // PAT-3: widths {400, 200} -> asc [200, 400] (200, 600); desc [400, 200] (400, 600)
        // Better crafted example where ascending has 0 shared internal knives but reordered shares ALL internal knives:
        // PAT-A: {150, 450} -> asc knives {150, 600}; desc knives {450, 600}
        // PAT-B: {450, 150}? Same. Use:
        // PAT-A: {100, 500} -> asc {100, 600}, desc {500, 600}
        // PAT-B: {200, 300, 100} -> asc {100, 300, 600}, reordered [300, 200, 100] -> {300, 500, 600}!
        // PAT-C: {300, 200, 100} vs {300, 300} -> knives {300, 600}!
        // Under fixed ascending:
        //   PAT-A {100, 600} <-> PAT-B {100, 300, 600} (cost 1) <-> PAT-C {300, 600} (cost 1) = 2
        // Now make PAT-A = {500, 100} (no, asc is {100, 600}) and PAT-C = {500, 200} (asc {200, 700}, desc {500, 700}):
        //   PAT-1: {120, 480} -> asc {120, 600}, desc {480, 600}
        //   PAT-2: {200, 280, 120} -> asc {120, 320, 600}, reordered [280, 200, 120] -> {280, 480, 600}
        //   PAT-3: {280, 320} -> asc {280, 600}, desc {320, 600}
        // Wait: even simpler!
        //   P1: {100, 300, 400} -> asc {100, 400, 800}
        //   P2: {300, 500}      -> asc {300, 800}, desc {500, 800}
        //   P3: {200, 300, 300} -> asc {200, 500, 800}
        // Fixed ascending:
        //   P1 {100, 400, 800} <-> P2 {300, 800}: shared={800}, cost = max(2,1)=2
        //   P2 {300, 800} <-> P3 {200, 500, 800}: shared={800}, cost = max(1,2)=2
        //   P1 {100, 400, 800} <-> P3 {200, 500, 800}: shared={800}, cost = max(2,2)=2
        //   So ANY order under fixed ascending costs 4 knife changes!
        // With Viterbi strip reordering:
        //   P1: [300, 100, 400] -> knives {300, 400, 800}  OR  [400, 100, 300] -> {400, 500, 800}
        //   P2: [500, 300]      -> knives {500, 800}
        //   P3: [200, 300, 300] -> knives {200, 500, 800}
        //   P1->P2 cost = max(1, 0) = 1 (shares 500, 800!)
        //   P2->P3 cost = max(0, 1) = 1 (shares 500, 800!)
        //   Total = 2 knife changes (50% reduction over legacy 4)!
        SlittingResult.Pattern p1 = pattern("PAT-1", 800,
                List.of(new SlittingResult.Station(100, 1), new SlittingResult.Station(300, 1), new SlittingResult.Station(400, 1)),
                List.of(new SlittingResult.Allocation("O1", 1), new SlittingResult.Allocation("O2", 1), new SlittingResult.Allocation("O3", 1)));
        SlittingResult.Pattern p2 = pattern("PAT-2", 800,
                List.of(new SlittingResult.Station(300, 1), new SlittingResult.Station(500, 1)),
                List.of(new SlittingResult.Allocation("O2", 1), new SlittingResult.Allocation("O4", 1)));
        SlittingResult.Pattern p3 = pattern("PAT-3", 800,
                List.of(new SlittingResult.Station(200, 1), new SlittingResult.Station(300, 2)),
                List.of(new SlittingResult.Allocation("O5", 1), new SlittingResult.Allocation("O2", 2)));

        var legacy = KnifeSetupSequenceOptimizer.optimize(List.of(p1, p2, p3), 0, 0);
        var joint = KnifeSetupSequenceOptimizer.optimizeJoint(List.of(p1, p2, p3), 0, 0, null);

        assertEquals(4, legacy.estimatedKnifeChanges(), "固定升序任意车序均需 4 次换刀");
        assertTrue(joint.estimatedKnifeChanges() <= 2,
                "条序重排 Viterbi DP 应将换刀压降至 <= 2 次，实际=" + joint.estimatedKnifeChanges());
        assertNotNull(joint.knifeSequenceSummary());
        assertTrue(joint.knifeSequenceSummary().stripReorderedPatterns() >= 1);
        for (SlittingResult.Pattern pat : joint.orderedPatterns()) {
            assertNotNull(pat.stripOrderMm(), "联合优化模式下每车必须输出 stripOrderMm");
            assertEquals(pat.patternWidthMm(), pat.stripOrderMm().stream().mapToInt(Integer::intValue).sum());
        }
    }

    @Test
    void mospConstraintReducesPeakOpenStacks() {
        // Interleaved orders across 6 patterns:
        // Original order: (A,B), (C,D), (E,F), (A,B), (C,D), (E,F) -> all 6 stacks stay open simultaneously (MOSP=6)!
        // Reordered: (A,B), (A,B), (C,D), (C,D), (E,F), (E,F) -> MOSP=2!
        SlittingResult.Pattern p1 = pattern("PAT-1", 600, List.of(new SlittingResult.Station(300, 2)),
                List.of(new SlittingResult.Allocation("ORD-A", 1), new SlittingResult.Allocation("ORD-B", 1)));
        SlittingResult.Pattern p2 = pattern("PAT-2", 600, List.of(new SlittingResult.Station(200, 1), new SlittingResult.Station(400, 1)),
                List.of(new SlittingResult.Allocation("ORD-C", 1), new SlittingResult.Allocation("ORD-D", 1)));
        SlittingResult.Pattern p3 = pattern("PAT-3", 600, List.of(new SlittingResult.Station(250, 1), new SlittingResult.Station(350, 1)),
                List.of(new SlittingResult.Allocation("ORD-E", 1), new SlittingResult.Allocation("ORD-F", 1)));
        SlittingResult.Pattern p4 = pattern("PAT-4", 600, List.of(new SlittingResult.Station(300, 2)),
                List.of(new SlittingResult.Allocation("ORD-A", 1), new SlittingResult.Allocation("ORD-B", 1)));
        SlittingResult.Pattern p5 = pattern("PAT-5", 600, List.of(new SlittingResult.Station(200, 1), new SlittingResult.Station(400, 1)),
                List.of(new SlittingResult.Allocation("ORD-C", 1), new SlittingResult.Allocation("ORD-D", 1)));
        SlittingResult.Pattern p6 = pattern("PAT-6", 600, List.of(new SlittingResult.Station(250, 1), new SlittingResult.Station(350, 1)),
                List.of(new SlittingResult.Allocation("ORD-E", 1), new SlittingResult.Allocation("ORD-F", 1)));

        var outcome = KnifeSetupSequenceOptimizer.optimizeJoint(List.of(p1, p2, p3, p4, p5, p6), 0, 0, 2);
        var summary = outcome.knifeSequenceSummary();
        assertNotNull(summary);
        assertEquals(6, summary.baselineMaxOpenStacks());
        assertEquals(2, summary.maxOpenStacks());
        assertTrue(summary.openStackLimitSatisfied());
    }

    @Test
    void industrialFixturesComparisonAndJsonRoundTrip() throws Exception {
        List<SlittingProblem.Order> orders27 = OrToolsLargeScalePerfTests.t61Orders27();
        List<SlittingProblem.Order> orders53 = OrToolsLargeScalePerfTests.t29Djx188Orders53();
        List<SlittingProblem.Order> orders86 = Files.readAllLines(Path.of("src/test/resources/fixtures/slitting/t9-est188-86.csv"))
                .stream().skip(1).map(line -> {
                    String[] f = line.split(",");
                    return new SlittingProblem.Order(f[0], Integer.parseInt(f[1]), Long.parseLong(f[2]),
                            Integer.parseInt(f[3]), "不电晕/不涂布");
                }).toList();
        List<SlittingProblem.Order> orders110 = OrToolsLargeScalePerfTests.t29Orders110();

        record Case(int size, SlittingProblem base) {}
        List<Case> cases = List.of(
                new Case(27, new SlittingProblem("1", "mm", 3580, 100, 100, 3300, 3380, 5, 30, "QUALITY", orders27, 60)),
                new Case(53, new SlittingProblem("1", "mm", 4600, 100, 100, 4300, 4400, 5, 30, "QUALITY", orders53, 60)),
                new Case(86, new SlittingProblem("1", "mm", 4600, 100, 100, 4300, 4400, 5, 30, "QUALITY", orders86, 60)),
                new Case(110, new SlittingProblem("1", "mm", 4600, 100, 100, 4300, 4400, 5, 30, "QUALITY", orders110, 60))
        );

        try (var solver = new LinearSlittingSolverEngine()) {
            for (Case c : cases) {
                SlittingResult legacyRes = solver.solve(c.base());
                SlittingProblem jointProb = c.base().withKnifeSequence(SlittingProblem.KNIFE_SEQ_JOINT_STRIP_MOSP, null);
                SlittingResult jointRes = solver.solve(jointProb);

                SlittingValidation.validateResult(jointProb, jointRes);
                assertNull(legacyRes.knifeSequenceSummary(), "LEGACY 模式不得输出 knifeSequenceSummary");
                assertNotNull(jointRes.knifeSequenceSummary(), "JOINT_STRIP_MOSP 模式必须输出 knifeSequenceSummary");

                int[] legOrder = new int[legacyRes.patterns().size()];
                for (int i = 0; i < legOrder.length; i++) legOrder[i] = i;
                int legacyMosp = KnifeStripAndMospOptimizer.evaluateOpenStacks(legacyRes.patterns(), legOrder).maxOpenStacks();
                var ks = jointRes.knifeSequenceSummary();

                System.out.printf(Locale.ROOT,
                        "[1D-P0-2B] orders=%d patterns=%d | LEGACY knife=%d mosp=%d | JOINT knife=%d mosp=%d (reordered=%d, span=%d)%n",
                        c.size(), jointRes.patterns().size(),
                        legacyRes.estimatedKnifeChanges(), legacyMosp,
                        jointRes.estimatedKnifeChanges(), ks.maxOpenStacks(),
                        ks.stripReorderedPatterns(), ks.totalOpenStackSpan());

                assertTrue(jointRes.estimatedKnifeChanges() <= legacyRes.estimatedKnifeChanges(),
                        "JOINT 模式换刀次数不应劣于 LEGACY 模式");

                // Round-trip SlittingInternalJson
                SlittingProblem roundProb = SlittingInternalJson.readProblem(SlittingInternalJson.writeProblem(jointProb));
                assertEquals(jointProb.knifeSequenceMode(), roundProb.knifeSequenceMode());
                SlittingResult roundRes = SlittingInternalJson.readResult(SlittingInternalJson.writeResult(jointRes));
                assertEquals(jointRes.knifeSequenceSummary(), roundRes.knifeSequenceSummary());
                assertEquals(jointRes.patterns().get(0).stripOrderMm(), roundRes.patterns().get(0).stripOrderMm());
            }
        }
    }
}
