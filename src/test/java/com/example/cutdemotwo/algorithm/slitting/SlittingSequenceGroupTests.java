package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 一维搭切统一逐车序号组统计验证：
 * 覆盖唯一宽幅、同宽幅多订单跨车分配、OR-Tools 隔离进程 IPC 往返及 HiGHS 全通道回归。
 */
class SlittingSequenceGroupTests {

    @Test
    void uniqueWidthsYieldsPatternCountEqualsSequenceGroupCountOnBothEngines() {
        // 3*(500+600) + 4*(500+500) = 11 条 500mm + 3 条 600mm，0 超产，3 车组与 4 车组各 1 组
        SlittingProblem problem = new SlittingProblem(
                "1", "mm", 1200, 10, 10, 1000, 1180, 10, 0, "QUALITY",
                List.of(
                        new SlittingProblem.Order("O1", 500, 3000L, 11, "素色"),
                        new SlittingProblem.Order("O2", 600, 3000L, 3, "素色")
                ),
                15);

        try (LinearSlittingSolverEngine ortools = new LinearSlittingSolverEngine()) {
            SlittingResult res = ortools.solve(problem);
            SlittingValidation.validateResult(problem, res);
            assertNotNull(res.sequenceGroupSummary());
            assertEquals(res.patterns().size(), res.sequenceGroupSummary().totalSequenceGroups());
            assertEquals(2, res.sequenceGroupSummary().distinctOrderCount());
            assertEquals(1, res.sequenceGroupSummary().oddCarGroups());
            assertEquals(0, res.sequenceGroupSummary().oneCarGroups());
            assertEquals(1, res.sequenceGroupSummary().smallCarGroups());
        }

        try (HighsSlittingSolverEngine highs = new HighsSlittingSolverEngine()) {
            if (highs.isAvailable()) {
                SlittingResult res = highs.solve(problem);
                SlittingValidation.validateResult(problem, res);
                assertNotNull(res.sequenceGroupSummary());
                assertEquals(res.patterns().size(), res.sequenceGroupSummary().totalSequenceGroups());
                assertEquals(2, res.sequenceGroupSummary().distinctOrderCount());
            }
        }
    }

    @Test
    void multiOrderSameWidthCountsCrossCarSequenceGroupsAndSurvivesIpcRoundTrip() {
        // 两个不同订单序号共享同宽 500mm：BATCH_FIRST 拆出 4车(ORD-1+ORD-2) + 1车(ORD-1+ORD-1)
        SlittingProblem multiOrderProblem = new SlittingProblem(
                "1", "mm", 1040, 20, 20, 1000, 1000, 10, 0, "FAST",
                List.of(
                        new SlittingProblem.Order("ORD-1", 500, 2000L, 6, "素色"),
                        new SlittingProblem.Order("ORD-2", 500, 2000L, 4, "素色")
                ),
                15);

        try (LinearSlittingSolverEngine ortools = new LinearSlittingSolverEngine()) {
            SlittingResult res = ortools.solve(multiOrderProblem);
            SlittingValidation.validateResult(multiOrderProblem, res);
            SlittingResult.SequenceGroupSummary sg = res.sequenceGroupSummary();
            assertNotNull(sg);
            assertEquals(1, res.patterns().size(), "仅 1 个 500×2 刀组");
            assertEquals(2, sg.totalSequenceGroups(), "同宽两单 4车(ORD-1+ORD-2)+1车(ORD-1×2) 拆出 2 个序号组");
            assertEquals(2, sg.distinctOrderCount());
            assertEquals(1, sg.oddCarGroups());
            assertEquals(1, sg.oneCarGroups());
            assertEquals(1, sg.smallCarGroups());

            // IPC JSON 往返保真
            byte[] encoded = SlittingInternalJson.writeResult(res);
            SlittingResult decoded = SlittingInternalJson.readResult(encoded);
            assertEquals(sg, decoded.sequenceGroupSummary());
            SlittingValidation.validateResult(multiOrderProblem, decoded);
        }

        try (HighsSlittingSolverEngine highs = new HighsSlittingSolverEngine()) {
            if (highs.isAvailable()) {
                SlittingResult res = highs.solve(multiOrderProblem);
                SlittingValidation.validateResult(multiOrderProblem, res);
                assertNotNull(res.sequenceGroupSummary());
                assertEquals(1, res.patterns().size());
                assertEquals(2, res.sequenceGroupSummary().totalSequenceGroups());
                assertEquals(2, res.sequenceGroupSummary().distinctOrderCount());
            }
        }
    }

    @Test
    void explicitSequenceBlocksPreserveOptimalSplitWithoutGreedyDegradation() {
        SlittingProblem problem = new SlittingProblem(
                "1", "mm", 1040, 20, 20, 1000, 1000, 10, 0, "QUALITY",
                List.of(
                        new SlittingProblem.Order("ORD-1", 500, 2000L, 6, "素色"),
                        new SlittingProblem.Order("ORD-2", 500, 2000L, 4, "素色")
                ),
                15);
        List<SlittingResult.Pattern> patterns = List.of(new SlittingResult.Pattern(
                "PAT-1", 1000, 1000, 2000L, "素色", 5,
                List.of(new SlittingResult.Station(500, 2)),
                List.of(new SlittingResult.Allocation("ORD-1", 6), new SlittingResult.Allocation("ORD-2", 4)),
                null,
                List.of(
                        new SlittingResult.SequenceBlock(3, List.of(new SlittingResult.Allocation("ORD-1", 2))),
                        new SlittingResult.SequenceBlock(2, List.of(new SlittingResult.Allocation("ORD-2", 2)))
                )));
        List<SlittingResult.Fulfillment> fulfillment = List.of(
                new SlittingResult.Fulfillment("ORD-1", 6, 6, 0, 0),
                new SlittingResult.Fulfillment("ORD-2", 4, 4, 0, 0));

        SlittingResult.SequenceGroupSummary sg =
                SlittingSequenceGroupSupport.computeSummary(problem, patterns, fulfillment);
        assertEquals(2, sg.totalSequenceGroups());
        assertEquals(2, sg.distinctOrderCount());
        assertEquals(1, sg.oddCarGroups());
        assertEquals(0, sg.oneCarGroups(), "显式 sequenceBlocks 不得被 BATCH_FIRST 退化出 1 车");
        assertEquals(2, sg.smallCarGroups());
    }
}
