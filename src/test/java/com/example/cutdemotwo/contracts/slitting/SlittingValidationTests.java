package com.example.cutdemotwo.contracts.slitting;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SlittingValidationTests {

    private SlittingProblem validProblem() {
        return new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, 20, "FAST",
                List.of(
                        new SlittingProblem.Order("O1", 500, 3000, 2, "素色"),
                        new SlittingProblem.Order("O2", 600, 3000, 2, "素色")
                ), 5);
    }

    private SlittingResult validResult(SlittingProblem problem) {
        var stations = List.of(new SlittingResult.Station(500, 1), new SlittingResult.Station(600, 1));
        var allocs = List.of(new SlittingResult.Allocation("O1", 2), new SlittingResult.Allocation("O2", 2));
        var pattern = new SlittingResult.Pattern("P1", 1180, 1100, 3000, "素色", 2, stations, allocs);
        var fulfillments = List.of(
                new SlittingResult.Fulfillment("O1", 2, 2, 0, 0),
                new SlittingResult.Fulfillment("O2", 2, 2, 0, 0)
        );
        return new SlittingResult("1", "mm", "ortools-1d", "1.0", "FEASIBLE", false,
                List.of(pattern), fulfillments, 1100L * 3000 * 2, 1200L * 3000 * 2, 1180L * 3000 * 2, 0);
    }

    @Test
    void validProblemAndResultPassValidation() {
        var p = validProblem();
        assertDoesNotThrow(() -> SlittingValidation.validateProblem(p));
        var r = validResult(p);
        assertDoesNotThrow(() -> SlittingValidation.validateResult(p, r));
    }

    @Test
    void invalidDimensionsAndCapAreRejected() {
        var p = validProblem();
        assertThrows(SlittingValidation.ValidationException.class, () ->
                SlittingValidation.validateProblem(new SlittingProblem("1", "mm", 1200, 700, 600, 1000, 1180, 10, 20, "FAST", p.orders(), 5)));
        assertThrows(SlittingValidation.ValidationException.class, () ->
                SlittingValidation.validateProblem(new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, -1, "FAST", p.orders(), 5)));
        assertThrows(SlittingValidation.ValidationException.class, () ->
                SlittingValidation.validateProblem(new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, 20, "UNKNOWN", p.orders(), 5)));
    }

    @Test
    void overCapExceededIsDetectedAndRejected() {
        var p = new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, 0, "FAST",
                List.of(new SlittingProblem.Order("O1", 500, 3000, 2, "素色")), 5);
        var stations = List.of(new SlittingResult.Station(500, 2));
        var allocs = List.of(new SlittingResult.Allocation("O1", 4)); // produced 4, requested 2 -> overproduced 2 > cap 0
        var pattern = new SlittingResult.Pattern("P1", 1180, 1000, 3000, "素色", 2, stations, allocs);
        var fulfillments = List.of(new SlittingResult.Fulfillment("O1", 2, 4, 0, 2));
        var r = new SlittingResult("1", "mm", "ortools-1d", "1.0", "FEASIBLE", false,
                List.of(pattern), fulfillments, 1000L * 3000 * 2, 1200L * 3000 * 2, 1180L * 3000 * 2, 2);
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateResult(p, r));
    }

    @Test void millimetreLengthsAreAcceptedButOverflowingTrimsAreRejected() {
        var p=validProblem();
        assertThrows(SlittingValidation.ValidationException.class,()->SlittingValidation.validateProblem(
                new SlittingProblem("1","mm",1200,Integer.MAX_VALUE,Integer.MAX_VALUE,1000,1180,10,20,"FAST",p.orders(),5)));
        assertDoesNotThrow(()->SlittingValidation.validateProblem(
                new SlittingProblem("1","mm",1200,10,10,1000,1180,10,20,"FAST",
                        List.of(new SlittingProblem.Order("O1",500,3001,2,"素色")),5)));
    }
    @Test void assignmentMustMatchEveryWidthLengthAndSurfaceAndCandidateWidth() {
        var p=validProblem();var good=validResult(p);var base=good.patterns().get(0);
        var wrong=List.of(
                new SlittingResult.Pattern("P1",1180,1100,3000,"素色",2,List.of(new SlittingResult.Station(550,2)),base.allocations()),
                new SlittingResult.Pattern("P1",1180,1100,6000,"素色",2,base.stations(),base.allocations()),
                new SlittingResult.Pattern("P1",1180,1100,3000,"涂层",2,base.stations(),base.allocations()),
                new SlittingResult.Pattern("P1",100,1100,3000,"素色",2,base.stations(),base.allocations()),
                new SlittingResult.Pattern("P1",1179,1100,3000,"素色",2,base.stations(),base.allocations()));
        for(var pattern:wrong)assertThrows(SlittingValidation.ValidationException.class,()->SlittingValidation.validateResult(p,
                new SlittingResult("1","mm","ortools-1d","1","FEASIBLE",false,List.of(pattern),good.fulfillment(),
                        good.pieceAreaMm2(),good.motherAreaMm2(),good.usableAreaMm2(),0)));
    }
    @Test void emptyResultsAndAreaOrOptimalityClaimsAreIndependentlyChecked() {
        var p=validProblem();var good=validResult(p);
        for(var bad:List.of(
                new SlittingResult("1","mm","ortools-1d","1","FEASIBLE",true,good.patterns(),good.fulfillment(),good.pieceAreaMm2(),good.motherAreaMm2(),good.usableAreaMm2(),0),
                new SlittingResult("1","mm","ortools-1d","1","FEASIBLE",false,good.patterns(),good.fulfillment(),-1,good.motherAreaMm2(),good.usableAreaMm2(),0),
                new SlittingResult("1","mm","ortools-1d","1","NO_SOLUTION_FOUND",false,List.of(),List.of(),-1,0,0,0)))
            assertThrows(SlittingValidation.ValidationException.class,()->SlittingValidation.validateResult(p,bad));
    }
    @Test void globalOverproductionCannotBeOffsetByMissingOrdersInOtherGroups() {
        var p=new SlittingProblem("1","mm",1000,0,0,1000,1000,1,0,"FAST",List.of(
                new SlittingProblem.Order("A",500,1000,1,"A"),new SlittingProblem.Order("B",500,1000,1,"B")),5);
        var pattern=new SlittingResult.Pattern("P1",1000,1000,1000,"A",1,List.of(new SlittingResult.Station(500,2)),
                List.of(new SlittingResult.Allocation("A",2)));
        var r=new SlittingResult("1","mm","ortools-1d","1","FEASIBLE",false,List.of(pattern),List.of(
                new SlittingResult.Fulfillment("A",1,2,0,1),new SlittingResult.Fulfillment("B",1,0,1,0)),1000000,1000000,1000000,1);
        assertThrows(SlittingValidation.ValidationException.class,()->SlittingValidation.validateResult(p,r));
    }

    @Test void advancedNewSolverParametersAreValidatedWhenPresent() {
        var base = validProblem();
        var validAdvanced = new SlittingProblem("1", "mm", 4600, 100, 100, 4300, 4400, 10, 30, "QUALITY",
                List.of(new SlittingProblem.Order("O1", 840, 1_350_000L, 40, "不电晕/不涂布")), 120,
                3, 300, 800, 4, 120_000L, true, 1e6, 1.0, 0.0, false);
        assertDoesNotThrow(() -> SlittingValidation.validateProblem(validAdvanced));
        assertEquals(60, validAdvanced.withTimeLimitSeconds(60).timeLimitSeconds());
        assertEquals(3, validAdvanced.withTimeLimitSeconds(60).topK());

        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, 20, "FAST", base.orders(), 5,
                        -1, null, null, null, null, null, null, null, null, null)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, 20, "FAST", base.orders(), 5,
                        null, 0, null, null, null, null, null, null, null, null)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, 20, "FAST", base.orders(), 5,
                        null, null, 0, null, null, null, null, null, null, null)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, 20, "FAST", base.orders(), 5,
                        null, null, null, 0, null, null, null, null, null, null)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, 20, "FAST", base.orders(), 5,
                        null, null, null, null, 500L, null, null, null, null, null)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                new SlittingProblem("1", "mm", 1200, 10, 10, 1000, 1180, 10, 20, "FAST", base.orders(), 181)));
    }

    @Test void batchRegularizationFieldsAndSummaryAreStrictlyValidated() throws Exception {
        var base = validProblem();

        // 1. 默认 null / OFF 不允许携带 minRepetitionsPerPattern 或 maxExtraRolls
        assertDoesNotThrow(() -> SlittingValidation.validateProblem(base.withBatchRegularization("OFF", null, null)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                base.withBatchRegularization(null, 4, null)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                base.withBatchRegularization("OFF", null, 4)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                base.withBatchRegularization("INVALID_MODE", 4, 4)));

        // 2. 开启模式参数边界（minReps 须为 2..50 偶数；maxExtraRolls 默认 0，范围 0..100）
        var defaultEnabled = base.withBatchRegularization("ZERO_OVER_EVEN", null, null);
        assertEquals(4, defaultEnabled.effectiveMinRepetitionsPerPattern());
        assertEquals(0, defaultEnabled.effectiveMaxExtraRolls());
        assertDoesNotThrow(() -> SlittingValidation.validateProblem(defaultEnabled));
        assertDoesNotThrow(() -> SlittingValidation.validateProblem(
                base.withBatchRegularization("EVEN_HALFSPACE", 4, 4)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                base.withBatchRegularization("EVEN_HALFSPACE", 3, 4)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                base.withBatchRegularization("EVEN_HALFSPACE", 52, 4)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                base.withBatchRegularization("ZERO_OVER_EVEN", 4, -1)));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateProblem(
                base.withBatchRegularization("ZERO_OVER_EVEN", 4, 101)));

        // 3. 默认 OFF 序列化省略全部新增字段（且不泄漏任何派生 is* 布尔键），保证严格反序列化与历史哈希兼容
        var mapper = tools.jackson.databind.json.JsonMapper.builder()
                .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        String jsonDefault = mapper.writeValueAsString(base);
        assertFalse(jsonDefault.contains("batchRegularizationMode"));
        assertFalse(jsonDefault.contains("batchRegularizationEnabled"));
        assertFalse(jsonDefault.contains("minRepetitionsPerPattern"));
        assertFalse(jsonDefault.contains("maxExtraRolls"));
        assertEquals(base, mapper.readValue(jsonDefault, SlittingProblem.class));
        var resDefault = validResult(base);
        assertFalse(mapper.writeValueAsString(resDefault).contains("batchRegularization"));

        // 4. 结果摘要独立一致性校验
        var regProblem = base.withBatchRegularization("EVEN_HALFSPACE", 2, 4);
        var baseRes = validResult(regProblem);
        var validSummary = new SlittingResult.BatchRegularizationSummary(
                "EVEN_HALFSPACE", "EVEN_HALFSPACE", 0, 0, 2, 0, false, null);
        var validRegResult = new SlittingResult(
                baseRes.schemaVersion(), baseRes.unit(), baseRes.engine(), baseRes.engineVersion(),
                baseRes.status(), baseRes.optimalityProven(), baseRes.patterns(), baseRes.fulfillment(),
                baseRes.pieceAreaMm2(), baseRes.motherAreaMm2(), baseRes.usableAreaMm2(), baseRes.totalOverproduced(),
                null, null, validSummary);
        assertDoesNotThrow(() -> SlittingValidation.validateResult(regProblem, validRegResult));

        // 伪造奇数统计或 EVEN_HALFSPACE 未回退却含小于最小批量刀组 -> 拒收
        var forgedOdd = new SlittingResult.BatchRegularizationSummary(
                "EVEN_HALFSPACE", "EVEN_HALFSPACE", 1, 0, 2, 0, false, null);
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateResult(
                regProblem, new SlittingResult(
                        baseRes.schemaVersion(), baseRes.unit(), baseRes.engine(), baseRes.engineVersion(),
                        baseRes.status(), baseRes.optimalityProven(), baseRes.patterns(), baseRes.fulfillment(),
                        baseRes.pieceAreaMm2(), baseRes.motherAreaMm2(), baseRes.usableAreaMm2(), baseRes.totalOverproduced(),
                        null, null, forgedOdd)));

        var strictMin4 = base.withBatchRegularization("EVEN_HALFSPACE", 4, 4);
        var violatesMin4 = new SlittingResult.BatchRegularizationSummary(
                "EVEN_HALFSPACE", "EVEN_HALFSPACE", 0, 1, 2, 0, false, null);
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateResult(
                strictMin4, new SlittingResult(
                        baseRes.schemaVersion(), baseRes.unit(), baseRes.engine(), baseRes.engineVersion(),
                        baseRes.status(), baseRes.optimalityProven(), baseRes.patterns(), baseRes.fulfillment(),
                        baseRes.pieceAreaMm2(), baseRes.motherAreaMm2(), baseRes.usableAreaMm2(), baseRes.totalOverproduced(),
                        null, null, violatesMin4)));

        // 关闭批量规整却返回了 batchRegularization 摘要 -> 拒收
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateResult(
                base, validRegResult));

        // 5. engine 可选引擎字段校验与序列化兼容性
        assertNull(base.engine());
        assertFalse(mapper.writeValueAsString(base).contains("\"engine\""));
        assertDoesNotThrow(() -> SlittingValidation.validateProblem(base.withEngine(SlittingProblem.ENGINE_ORTOOLS)));
        assertDoesNotThrow(() -> SlittingValidation.validateProblem(base.withEngine(SlittingProblem.ENGINE_HIGHS)));
        assertThrows(SlittingValidation.ValidationException.class,
                () -> SlittingValidation.validateProblem(base.withEngine("unknown-1d")));

        // 6. sequenceGroupSummary 独立不变量验真
        var validSeq = new SlittingResult.SequenceGroupSummary(1, 2, 1, 0, 1);
        var withSeq = new SlittingResult(
                baseRes.schemaVersion(), baseRes.unit(), baseRes.engine(), baseRes.engineVersion(),
                baseRes.status(), baseRes.optimalityProven(), baseRes.patterns(), baseRes.fulfillment(),
                baseRes.pieceAreaMm2(), baseRes.motherAreaMm2(), baseRes.usableAreaMm2(), baseRes.totalOverproduced(),
                null, null, null, validSeq);
        assertDoesNotThrow(() -> SlittingValidation.validateResult(base, withSeq));

        // 伪造涉及序号数或 1车 > 奇数车 -> 拒收
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateResult(
                base, new SlittingResult(
                        baseRes.schemaVersion(), baseRes.unit(), baseRes.engine(), baseRes.engineVersion(),
                        baseRes.status(), baseRes.optimalityProven(), baseRes.patterns(), baseRes.fulfillment(),
                        baseRes.pieceAreaMm2(), baseRes.motherAreaMm2(), baseRes.usableAreaMm2(), baseRes.totalOverproduced(),
                        null, null, null, new SlittingResult.SequenceGroupSummary(1, 99, 1, 0, 1))));
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateResult(
                base, new SlittingResult(
                        baseRes.schemaVersion(), baseRes.unit(), baseRes.engine(), baseRes.engineVersion(),
                        baseRes.status(), baseRes.optimalityProven(), baseRes.patterns(), baseRes.fulfillment(),
                        baseRes.pieceAreaMm2(), baseRes.motherAreaMm2(), baseRes.usableAreaMm2(), baseRes.totalOverproduced(),
                        null, null, null, new SlittingResult.SequenceGroupSummary(1, 2, 0, 1, 1))));
    }

    @Test void maxDistinctWidthsAndSequenceBlocksAreStrictlyValidated() {
        var base = validProblem();
        var oneWidthLimit = new SlittingProblem(
                base.schemaVersion(), base.unit(), base.motherWidthMm(), base.leftTrimMm(), base.rightTrimMm(),
                base.minWidthMm(), base.maxWidthMm(), base.widthStepMm(), base.totalOverCap(), base.profile(),
                base.orders(), base.timeLimitSeconds(),
                null, null, null, 1, null, null, null, null, null, null);
        var tooManyWidths = validResult(oneWidthLimit);
        assertThrows(SlittingValidation.ValidationException.class,
                () -> SlittingValidation.validateResult(oneWidthLimit, tooManyWidths));

        var sameWidthProblem = new SlittingProblem(
                "1", "mm", 1040, 20, 20, 1000, 1000, 10, 0, "QUALITY",
                List.of(
                        new SlittingProblem.Order("ORD-1", 500, 2000L, 6, "素色"),
                        new SlittingProblem.Order("ORD-2", 500, 2000L, 4, "素色")
                ), 15);
        var stations = List.of(new SlittingResult.Station(500, 2));
        var allocs = List.of(new SlittingResult.Allocation("ORD-1", 6), new SlittingResult.Allocation("ORD-2", 4));
        var validBlocks = List.of(
                new SlittingResult.SequenceBlock(3, List.of(new SlittingResult.Allocation("ORD-1", 2))),
                new SlittingResult.SequenceBlock(2, List.of(new SlittingResult.Allocation("ORD-2", 2)))
        );
        var validWithBlocks = new SlittingResult(
                "1", "mm", "ortools-1d", "1", "FEASIBLE", false,
                List.of(new SlittingResult.Pattern("PAT-1", 1000, 1000, 2000L, "素色", 5, stations, allocs, null, validBlocks)),
                List.of(
                        new SlittingResult.Fulfillment("ORD-1", 6, 6, 0, 0),
                        new SlittingResult.Fulfillment("ORD-2", 4, 4, 0, 0)
                ),
                1000L * 2000 * 5, 1040L * 2000 * 5, 1000L * 2000 * 5, 0);
        assertDoesNotThrow(() -> SlittingValidation.validateResult(sameWidthProblem, validWithBlocks));

        // 块车数之和与刀型不一致 -> 拒收
        var wrongRepsBlocks = List.of(
                new SlittingResult.SequenceBlock(2, List.of(new SlittingResult.Allocation("ORD-1", 2))),
                new SlittingResult.SequenceBlock(2, List.of(new SlittingResult.Allocation("ORD-2", 2)))
        );
        assertThrows(SlittingValidation.ValidationException.class, () -> SlittingValidation.validateResult(
                sameWidthProblem,
                new SlittingResult(
                        "1", "mm", "ortools-1d", "1", "FEASIBLE", false,
                        List.of(new SlittingResult.Pattern("PAT-1", 1000, 1000, 2000L, "素色", 5, stations, allocs, null, wrongRepsBlocks)),
                        validWithBlocks.fulfillment(),
                        validWithBlocks.pieceAreaMm2(), validWithBlocks.motherAreaMm2(), validWithBlocks.usableAreaMm2(), 0)));
    }
}
