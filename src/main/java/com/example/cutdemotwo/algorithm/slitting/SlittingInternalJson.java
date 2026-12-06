package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一维求解器内部专用零依赖 JSON 编解码器（纯 JDK 17 标准库，无 Jackson/Spring 依赖）。
 * 仅服务于受控子进程 IPC（{@code LinearSlittingSolverEngine} 温热子进程与 {@code HighsProcessBridge} SciPy 通道）。
 */
final class SlittingInternalJson {
    private SlittingInternalJson() {}

    static byte[] writeProblem(SlittingProblem p) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        field(sb, "schemaVersion", p.schemaVersion(), true);
        field(sb, "unit", p.unit(), false);
        fieldInt(sb, "motherWidthMm", p.motherWidthMm());
        fieldInt(sb, "leftTrimMm", p.leftTrimMm());
        fieldInt(sb, "rightTrimMm", p.rightTrimMm());
        fieldInt(sb, "minWidthMm", p.minWidthMm());
        fieldInt(sb, "maxWidthMm", p.maxWidthMm());
        fieldInt(sb, "widthStepMm", p.widthStepMm());
        fieldInt(sb, "totalOverCap", p.totalOverCap());
        field(sb, "profile", p.profile(), false);
        sb.append(",\"orders\":[");
        for (int i = 0; i < p.orders().size(); i++) {
            if (i > 0) sb.append(',');
            SlittingProblem.Order o = p.orders().get(i);
            sb.append('{');
            field(sb, "id", o.id(), true);
            fieldInt(sb, "widthMm", o.widthMm());
            fieldLong(sb, "lengthMm", o.lengthMm());
            fieldInt(sb, "quantity", o.quantity());
            field(sb, "surfaceTreatment", o.surfaceTreatment(), false);
            sb.append('}');
        }
        sb.append(']');
        fieldInt(sb, "timeLimitSeconds", p.timeLimitSeconds());
        fieldOptInt(sb, "topK", p.topK());
        fieldOptInt(sb, "maxIterations", p.maxIterations());
        fieldOptInt(sb, "maxPatterns", p.maxPatterns());
        fieldOptInt(sb, "maxDistinctWidths", p.maxDistinctWidths());
        fieldOptLong(sb, "stageTimeLimitMs", p.stageTimeLimitMs());
        fieldOptBool(sb, "useOptimizedAssignment", p.useOptimizedAssignment());
        fieldOptDouble(sb, "underPenalty", p.underPenalty());
        fieldOptDouble(sb, "seqGroupAlpha", p.seqGroupAlpha());
        fieldOptDouble(sb, "seqGroupBeta", p.seqGroupBeta());
        fieldOptBool(sb, "lnsEnabled", p.lnsEnabled());
        fieldOptInt(sb, "maxKnives", p.maxKnives());
        fieldOptInt(sb, "minBladeSpacingMm", p.minBladeSpacingMm());
        fieldOptInt(sb, "forbiddenNarrowEdgeMinMm", p.forbiddenNarrowEdgeMinMm());
        fieldOptInt(sb, "forbiddenNarrowEdgeMaxMm", p.forbiddenNarrowEdgeMaxMm());
        fieldOptInt(sb, "kerfMm", p.kerfMm());
        if (p.candidateRollWidths() != null) {
            sb.append(",\"candidateRollWidths\":[");
            for (int i = 0; i < p.candidateRollWidths().size(); i++) {
                if (i > 0) sb.append(',');
                SlittingProblem.CandidateRollWidth c = p.candidateRollWidths().get(i);
                sb.append("{\"widthMm\":").append(c.widthMm());
                fieldOptInt(sb, "availableRolls", c.availableRolls());
                sb.append('}');
            }
            sb.append(']');
        }
        if (p.batchRegularizationMode() != null) field(sb, "batchRegularizationMode", p.batchRegularizationMode(), false);
        fieldOptInt(sb, "minRepetitionsPerPattern", p.minRepetitionsPerPattern());
        fieldOptInt(sb, "maxExtraRolls", p.maxExtraRolls());
        fieldOptInt(sb, "softMinWidthMm", p.softMinWidthMm());
        fieldOptInt(sb, "maxTailRolls", p.maxTailRolls());
        if (p.engine() != null) field(sb, "engine", p.engine(), false);
        if (p.knifeSequenceMode() != null) field(sb, "knifeSequenceMode", p.knifeSequenceMode(), false);
        fieldOptInt(sb, "maxOpenStacks", p.maxOpenStacks());
        sb.append('}');
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    static SlittingProblem readProblem(byte[] utf8) {
        Map<String, Object> m = asObj(parse(utf8));
        List<SlittingProblem.Order> orders = new ArrayList<>();
        for (Object item : asList(m.get("orders"))) {
            Map<String, Object> o = asObj(item);
            orders.add(new SlittingProblem.Order(
                    asStr(o.get("id")), asInt(o.get("widthMm")), asLong(o.get("lengthMm")),
                    asInt(o.get("quantity")), asStr(o.get("surfaceTreatment"))));
        }
        List<SlittingProblem.CandidateRollWidth> candidates = null;
        if (m.get("candidateRollWidths") != null) {
            candidates = new ArrayList<>();
            for (Object item : asList(m.get("candidateRollWidths"))) {
                Map<String, Object> c = asObj(item);
                candidates.add(new SlittingProblem.CandidateRollWidth(
                        asInt(c.get("widthMm")), asOptInt(c.get("availableRolls"))));
            }
        }
        return new SlittingProblem(
                asStr(m.get("schemaVersion")), asStr(m.get("unit")),
                asInt(m.get("motherWidthMm")), asInt(m.get("leftTrimMm")), asInt(m.get("rightTrimMm")),
                asInt(m.get("minWidthMm")), asInt(m.get("maxWidthMm")), asInt(m.get("widthStepMm")),
                asInt(m.get("totalOverCap")), asStr(m.get("profile")), orders,
                asInt(m.get("timeLimitSeconds")),
                asOptInt(m.get("topK")), asOptInt(m.get("maxIterations")),
                asOptInt(m.get("maxPatterns")), asOptInt(m.get("maxDistinctWidths")),
                asOptLong(m.get("stageTimeLimitMs")), asOptBool(m.get("useOptimizedAssignment")),
                asOptDouble(m.get("underPenalty")), asOptDouble(m.get("seqGroupAlpha")),
                asOptDouble(m.get("seqGroupBeta")), asOptBool(m.get("lnsEnabled")),
                asOptInt(m.get("maxKnives")), asOptInt(m.get("minBladeSpacingMm")),
                asOptInt(m.get("forbiddenNarrowEdgeMinMm")), asOptInt(m.get("forbiddenNarrowEdgeMaxMm")),
                asOptInt(m.get("kerfMm")), candidates,
                asStr(m.get("batchRegularizationMode")),
                asOptInt(m.get("minRepetitionsPerPattern")),
                asOptInt(m.get("maxExtraRolls")),
                asStr(m.get("engine")), asOptInt(m.get("softMinWidthMm")), asOptInt(m.get("maxTailRolls")),
                asStr(m.get("knifeSequenceMode")), asOptInt(m.get("maxOpenStacks")));
    }

    static byte[] writeResult(SlittingResult r) {
        StringBuilder sb = new StringBuilder(2048);
        appendResultJson(sb, r);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendResultJson(StringBuilder sb, SlittingResult r) {
        sb.append('{');
        field(sb, "schemaVersion", r.schemaVersion(), true);
        field(sb, "unit", r.unit(), false);
        field(sb, "engine", r.engine(), false);
        field(sb, "engineVersion", r.engineVersion(), false);
        field(sb, "status", r.status(), false);
        fieldBool(sb, "optimalityProven", r.optimalityProven());
        sb.append(",\"patterns\":[");
        for (int i = 0; i < r.patterns().size(); i++) {
            if (i > 0) sb.append(',');
            SlittingResult.Pattern p = r.patterns().get(i);
            sb.append('{');
            field(sb, "id", p.id(), true);
            fieldInt(sb, "rollWidthMm", p.rollWidthMm());
            fieldInt(sb, "patternWidthMm", p.patternWidthMm());
            fieldLong(sb, "lengthMm", p.lengthMm());
            field(sb, "surfaceTreatment", p.surfaceTreatment(), false);
            fieldInt(sb, "repetitions", p.repetitions());
            sb.append(",\"stations\":[");
            for (int j = 0; j < p.stations().size(); j++) {
                if (j > 0) sb.append(',');
                SlittingResult.Station s = p.stations().get(j);
                sb.append("{\"widthMm\":").append(s.widthMm())
                        .append(",\"countPerRepetition\":").append(s.countPerRepetition()).append('}');
            }
            sb.append("],\"allocations\":[");
            for (int j = 0; j < p.allocations().size(); j++) {
                if (j > 0) sb.append(',');
                SlittingResult.Allocation a = p.allocations().get(j);
                sb.append('{');
                field(sb, "orderId", a.orderId(), true);
                fieldInt(sb, "quantity", a.quantity());
                sb.append('}');
            }
            sb.append(']');
            fieldOptInt(sb, "motherWidthMm", p.motherWidthMm());
            if (p.sequenceBlocks() != null) {
                sb.append(",\"sequenceBlocks\":[");
                for (int j = 0; j < p.sequenceBlocks().size(); j++) {
                    if (j > 0) sb.append(',');
                    SlittingResult.SequenceBlock blk = p.sequenceBlocks().get(j);
                    sb.append("{\"repetitions\":").append(blk.repetitions()).append(",\"perRollAllocations\":[");
                    for (int k = 0; k < blk.perRollAllocations().size(); k++) {
                        if (k > 0) sb.append(',');
                        SlittingResult.Allocation a = blk.perRollAllocations().get(k);
                        sb.append('{');
                        field(sb, "orderId", a.orderId(), true);
                        fieldInt(sb, "quantity", a.quantity());
                        sb.append('}');
                    }
                    sb.append("]}");
                }
                sb.append(']');
            }
            if (p.stripOrderMm() != null) {
                fieldIntArray(sb, "stripOrderMm", p.stripOrderMm().stream().mapToInt(Integer::intValue).toArray(), false);
            }
            sb.append('}');
        }
        sb.append("],\"fulfillment\":[");
        for (int i = 0; i < r.fulfillment().size(); i++) {
            if (i > 0) sb.append(',');
            SlittingResult.Fulfillment f = r.fulfillment().get(i);
            sb.append('{');
            field(sb, "orderId", f.orderId(), true);
            fieldInt(sb, "requested", f.requested());
            fieldInt(sb, "produced", f.produced());
            fieldInt(sb, "missing", f.missing());
            fieldInt(sb, "overproduced", f.overproduced());
            sb.append('}');
        }
        sb.append(']');
        fieldLong(sb, "pieceAreaMm2", r.pieceAreaMm2());
        fieldLong(sb, "motherAreaMm2", r.motherAreaMm2());
        fieldLong(sb, "usableAreaMm2", r.usableAreaMm2());
        fieldInt(sb, "totalOverproduced", r.totalOverproduced());
        fieldOptInt(sb, "estimatedKnifeChanges", r.estimatedKnifeChanges());
        fieldOptInt(sb, "knifeChangesSaved", r.knifeChangesSaved());
        if (r.batchRegularization() != null) {
            SlittingResult.BatchRegularizationSummary b = r.batchRegularization();
            sb.append(",\"batchRegularization\":{");
            field(sb, "requestedMode", b.requestedMode(), true);
            field(sb, "appliedMode", b.appliedMode(), false);
            fieldInt(sb, "oddPatternCount", b.oddPatternCount());
            fieldInt(sb, "smallPatternCount", b.smallPatternCount());
            fieldInt(sb, "minRepetitionsObserved", b.minRepetitionsObserved());
            fieldInt(sb, "extraRollsUsed", b.extraRollsUsed());
            fieldBool(sb, "fallbackTriggered", b.fallbackTriggered());
            if (b.fallbackReason() != null) field(sb, "fallbackReason", b.fallbackReason(), false);
            sb.append('}');
        }
        if (r.rangeAdaptation() != null) {
            var a = r.rangeAdaptation();
            sb.append(",\"rangeAdaptation\":{\"requestedMinWidthMm\":").append(a.requestedMinWidthMm());
            fieldInt(sb, "effectiveMinWidthMm", a.effectiveMinWidthMm());
            fieldOptInt(sb, "softMinWidthMm", a.softMinWidthMm());
            fieldInt(sb, "tailRollCount", a.tailRollCount());
            fieldInt(sb, "tailPatternCount", a.tailPatternCount());
            fieldIntArray(sb, "bottleneckWidths", a.bottleneckWidths().stream().mapToInt(Integer::intValue).toArray(), false);
            sb.append('}');
        }
        if (r.sequenceGroupSummary() != null) {
            SlittingResult.SequenceGroupSummary sg = r.sequenceGroupSummary();
            sb.append(",\"sequenceGroupSummary\":{");
            sb.append("\"totalSequenceGroups\":").append(sg.totalSequenceGroups());
            fieldInt(sb, "distinctOrderCount", sg.distinctOrderCount());
            fieldInt(sb, "oddCarGroups", sg.oddCarGroups());
            fieldInt(sb, "oneCarGroups", sg.oneCarGroups());
            fieldInt(sb, "smallCarGroups", sg.smallCarGroups());
            sb.append('}');
        }
        if (r.knifeSequenceSummary() != null) {
            var ks = r.knifeSequenceSummary();
            sb.append(",\"knifeSequenceSummary\":{");
            field(sb, "mode", ks.mode(), true);
            fieldInt(sb, "originalKnifeChanges", ks.originalKnifeChanges());
            fieldInt(sb, "estimatedKnifeChanges", ks.estimatedKnifeChanges());
            fieldInt(sb, "knifeChangesSaved", ks.knifeChangesSaved());
            fieldInt(sb, "stripReorderedPatterns", ks.stripReorderedPatterns());
            fieldInt(sb, "maxOpenStacks", ks.maxOpenStacks());
            fieldInt(sb, "baselineMaxOpenStacks", ks.baselineMaxOpenStacks());
            fieldOptInt(sb, "maxOpenStacksLimit", ks.maxOpenStacksLimit());
            fieldBool(sb, "openStackLimitSatisfied", ks.openStackLimitSatisfied());
            fieldInt(sb, "totalOpenStackSpan", ks.totalOpenStackSpan());
            sb.append('}');
        }
        sb.append('}');
    }

    static SlittingResult readResult(byte[] utf8) {
        return readResultMap(asObj(parse(utf8)));
    }

    private static SlittingResult readResultMap(Map<String, Object> m) {
        List<SlittingResult.Pattern> patterns = new ArrayList<>();
        for (Object item : asList(m.get("patterns"))) {
            Map<String, Object> p = asObj(item);
            List<SlittingResult.Station> stations = new ArrayList<>();
            for (Object si : asList(p.get("stations"))) {
                Map<String, Object> s = asObj(si);
                stations.add(new SlittingResult.Station(asInt(s.get("widthMm")), asInt(s.get("countPerRepetition"))));
            }
            List<SlittingResult.Allocation> allocations = new ArrayList<>();
            for (Object ai : asList(p.get("allocations"))) {
                Map<String, Object> a = asObj(ai);
                allocations.add(new SlittingResult.Allocation(asStr(a.get("orderId")), asInt(a.get("quantity"))));
            }
            List<SlittingResult.SequenceBlock> sequenceBlocks = null;
            if (p.get("sequenceBlocks") != null) {
                sequenceBlocks = new ArrayList<>();
                for (Object bi : asList(p.get("sequenceBlocks"))) {
                    Map<String, Object> blk = asObj(bi);
                    List<SlittingResult.Allocation> perRoll = new ArrayList<>();
                    for (Object ai : asList(blk.get("perRollAllocations"))) {
                        Map<String, Object> a = asObj(ai);
                        perRoll.add(new SlittingResult.Allocation(asStr(a.get("orderId")), asInt(a.get("quantity"))));
                    }
                    sequenceBlocks.add(new SlittingResult.SequenceBlock(asInt(blk.get("repetitions")), perRoll));
                }
            }
            List<Integer> stripOrderMm = null;
            if (p.get("stripOrderMm") != null) {
                stripOrderMm = asList(p.get("stripOrderMm")).stream().map(SlittingInternalJson::asInt).toList();
            }
            patterns.add(new SlittingResult.Pattern(
                    asStr(p.get("id")), asInt(p.get("rollWidthMm")), asInt(p.get("patternWidthMm")),
                    asLong(p.get("lengthMm")), asStr(p.get("surfaceTreatment")), asInt(p.get("repetitions")),
                    stations, allocations, asOptInt(p.get("motherWidthMm")), sequenceBlocks, stripOrderMm));
        }
        List<SlittingResult.Fulfillment> fulfillment = new ArrayList<>();
        for (Object item : asList(m.get("fulfillment"))) {
            Map<String, Object> f = asObj(item);
            fulfillment.add(new SlittingResult.Fulfillment(
                    asStr(f.get("orderId")), asInt(f.get("requested")), asInt(f.get("produced")),
                    asInt(f.get("missing")), asInt(f.get("overproduced"))));
        }
        SlittingResult.BatchRegularizationSummary summary = null;
        if (m.get("batchRegularization") != null) {
            Map<String, Object> b = asObj(m.get("batchRegularization"));
            summary = new SlittingResult.BatchRegularizationSummary(
                    asStr(b.get("requestedMode")), asStr(b.get("appliedMode")),
                    asInt(b.get("oddPatternCount")), asInt(b.get("smallPatternCount")),
                    asInt(b.get("minRepetitionsObserved")), asInt(b.get("extraRollsUsed")),
                    asBool(b.get("fallbackTriggered")), asStr(b.get("fallbackReason")));
        }
        SlittingResult.SequenceGroupSummary seqSummary = null;
        if (m.get("sequenceGroupSummary") != null) {
            Map<String, Object> sg = asObj(m.get("sequenceGroupSummary"));
            seqSummary = new SlittingResult.SequenceGroupSummary(
                    asInt(sg.get("totalSequenceGroups")), asInt(sg.get("distinctOrderCount")),
                    asInt(sg.get("oddCarGroups")), asInt(sg.get("oneCarGroups")),
                    asInt(sg.get("smallCarGroups")));
        }
        SlittingResult.RangeAdaptationSummary adaptation = null;
        if (m.get("rangeAdaptation") != null) {
            var a = asObj(m.get("rangeAdaptation"));
            adaptation = new SlittingResult.RangeAdaptationSummary(asInt(a.get("requestedMinWidthMm")),
                    asInt(a.get("effectiveMinWidthMm")), asOptInt(a.get("softMinWidthMm")),
                    asInt(a.get("tailRollCount")), asInt(a.get("tailPatternCount")),
                    asList(a.get("bottleneckWidths")).stream().map(SlittingInternalJson::asInt).toList());
        }
        SlittingResult.KnifeSequenceSummary ksSummary = null;
        if (m.get("knifeSequenceSummary") != null) {
            var ks = asObj(m.get("knifeSequenceSummary"));
            ksSummary = new SlittingResult.KnifeSequenceSummary(
                    asStr(ks.get("mode")), asInt(ks.get("originalKnifeChanges")),
                    asInt(ks.get("estimatedKnifeChanges")), asInt(ks.get("knifeChangesSaved")),
                    asInt(ks.get("stripReorderedPatterns")), asInt(ks.get("maxOpenStacks")),
                    asInt(ks.get("baselineMaxOpenStacks")), asOptInt(ks.get("maxOpenStacksLimit")),
                    asBool(ks.get("openStackLimitSatisfied")), asInt(ks.get("totalOpenStackSpan")));
        }
        return new SlittingResult(
                asStr(m.get("schemaVersion")), asStr(m.get("unit")),
                asStr(m.get("engine")), asStr(m.get("engineVersion")),
                asStr(m.get("status")), asBool(m.get("optimalityProven")),
                patterns, fulfillment,
                asLong(m.get("pieceAreaMm2")), asLong(m.get("motherAreaMm2")), asLong(m.get("usableAreaMm2")),
                asInt(m.get("totalOverproduced")),
                asOptInt(m.get("estimatedKnifeChanges")), asOptInt(m.get("knifeChangesSaved")),
                summary, seqSummary, adaptation, ksSummary);
    }

    static byte[] writeDiagnostics(OrToolsSlittingDiagnostics d) {
        StringBuilder sb = new StringBuilder(256);
        appendDiagnosticsJson(sb, d);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendDiagnosticsJson(StringBuilder sb, OrToolsSlittingDiagnostics d) {
        sb.append("{\"rollsLowerBound\":").append(d.rollsLowerBound());
        fieldBool(sb, "l1RollsOptimalProven", d.l1RollsOptimalProven());
        fieldInt(sb, "patternsLowerBound", d.patternsLowerBound());
        fieldBool(sb, "l2PatternsOptimalProven", d.l2PatternsOptimalProven());
        field(sb, "channel", d.channel(), false);
        field(sb, "backend", d.backend(), false);
        fieldInt(sb, "fullSpacePatternCount", d.fullSpacePatternCount());
        fieldBool(sb, "fullSpaceComplete", d.fullSpaceComplete());
        fieldLong(sb, "elapsedMs", d.elapsedMs());
        sb.append('}');
    }

    static byte[] writeInlineWorkerSuccess(SlittingResult r, OrToolsSlittingDiagnostics d) {
        StringBuilder sb = new StringBuilder(2304);
        sb.append("{\"status\":\"OK\",\"result\":");
        appendResultJson(sb, r);
        sb.append(",\"diagnostics\":");
        appendDiagnosticsJson(sb, d);
        sb.append('}');
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    record InlineWorkerPayload(String status, SlittingResult result, OrToolsSlittingDiagnostics diagnostics) {}

    static InlineWorkerPayload readInlineWorkerPayload(String line) {
        if (line == null || line.isBlank()) {
            return new InlineWorkerPayload("ERROR", null, null);
        }
        Map<String, Object> m = asObj(parse(line.getBytes(StandardCharsets.UTF_8)));
        String status = asStr(m.get("status"));
        if (!"OK".equals(status)) {
            return new InlineWorkerPayload(status == null ? "ERROR" : status, null, null);
        }
        SlittingResult res = readResultMap(asObj(m.get("result")));
        OrToolsSlittingDiagnostics diag = m.get("diagnostics") == null
                ? null
                : readDiagnosticsMap(asObj(m.get("diagnostics")));
        return new InlineWorkerPayload("OK", res, diag);
    }

    static OrToolsSlittingDiagnostics readDiagnostics(byte[] utf8) {
        return readDiagnosticsMap(asObj(parse(utf8)));
    }

    private static OrToolsSlittingDiagnostics readDiagnosticsMap(Map<String, Object> m) {
        return new OrToolsSlittingDiagnostics(
                asInt(m.get("rollsLowerBound")), asBool(m.get("l1RollsOptimalProven")),
                asInt(m.get("patternsLowerBound")), asBool(m.get("l2PatternsOptimalProven")),
                asStr(m.get("channel")), asStr(m.get("backend")),
                asInt(m.get("fullSpacePatternCount")), asBool(m.get("fullSpaceComplete")),
                asLong(m.get("elapsedMs")));
    }

    static byte[] writeHighsRequest(HighsProcessBridge.GroupSolveRequest r) {
        int approx = 256 + (r.rowVal() == null ? 0 : r.rowVal().length * 6);
        StringBuilder sb = new StringBuilder(Math.max(512, approx));
        sb.append('{');
        fieldIntArray(sb, "widths", r.widths(), true);
        fieldIntArray(sb, "demands", r.demands(), false);
        fieldIntArray(sb, "rollWidths", r.rollWidths(), false);
        fieldIntArray(sb, "pieceWidths", r.pieceWidths(), false);
        fieldIntArray(sb, "distinctCounts", r.distinctCounts(), false);
        fieldIntArray(sb, "totalStrips", r.totalStrips(), false);
        fieldIntArray(sb, "colPtr", r.colPtr(), false);
        fieldIntArray(sb, "rowIdx", r.rowIdx(), false);
        fieldIntArray(sb, "rowVal", r.rowVal(), false);
        fieldInt(sb, "maxWidthMm", r.maxWidthMm());
        fieldInt(sb, "overCap", r.overCap());
        field(sb, "profile", r.profile(), false);
        fieldInt(sb, "channelAThreshold", r.channelAThreshold());
        sb.append(",\"timeLimitSec\":").append(r.timeLimitSec());
        fieldInt(sb, "minRepetitions", r.minRepetitions());
        fieldInt(sb, "maxExtraRolls", r.maxExtraRolls());
        fieldInt(sb, "maxTotalRollsCap", r.maxTotalRollsCap());
        fieldBool(sb, "lpOnly", r.lpOnly());
        sb.append('}');
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    static HighsProcessBridge.GroupSolveResponse readHighsResponse(byte[] utf8) {
        Map<String, Object> m = asObj(parse(utf8));
        return new HighsProcessBridge.GroupSolveResponse(
                asStr(m.get("status")), asStr(m.get("channel")),
                asInt(m.get("rollsLowerBound")), asBool(m.get("l1RollsOptimalProven")),
                asInt(m.get("patternsLowerBound")), asBool(m.get("l2PatternsOptimalProven")),
                asInt(m.get("totalRolls")), asInt(m.get("totalOverproduced")),
                asInt(m.get("lpCalls")), asInt(m.get("poolSize")),
                asIntArray(m.get("selectedIndices")), asIntArray(m.get("selectedRepetitions")));
    }

    static byte[] writeGenericHighsRequest(HighsProcessBridge.GenericSolveRequest r) {
        int approx = 512 + (r.rowVal() == null ? 0 : r.rowVal().length * 10);
        StringBuilder sb = new StringBuilder(approx);
        sb.append("{\"op\":\"generic_solve\"");
        fieldBool(sb, "mip", r.mip());
        fieldInt(sb, "numVars", r.numVars());
        fieldInt(sb, "numRows", r.numRows());
        fieldDoubleArray(sb, "obj", r.obj());
        fieldDoubleArrayNullableInf(sb, "lb", r.lb());
        fieldDoubleArrayNullableInf(sb, "ub", r.ub());
        fieldBoolArray(sb, "integerVar", r.integerVar());
        sb.append(",\"rowSense\":[");
        for (int i = 0; i < r.rowSense().length; i++) {
            if (i > 0) sb.append(',');
            appendString(sb, r.rowSense()[i].code);
        }
        sb.append(']');
        fieldDoubleArray(sb, "rhs", r.rhs());
        fieldIntArray(sb, "colPtr", r.colPtr(), false);
        fieldIntArray(sb, "rowIdx", r.rowIdx(), false);
        fieldDoubleArray(sb, "rowVal", r.rowVal());
        fieldInt(sb, "nodeLimit", r.nodeLimit());
        sb.append(",\"timeLimitSec\":").append(r.timeLimitSec());
        sb.append('}');
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    static byte[] writeGenericHighsBatchLpRequest(
            HighsProcessBridge.GenericSolveRequest template,
            List<HighsProcessBridge.GenericSolveRequest> items,
            double totalTimeLimitSec
    ) {
        int approx = 512 + (template.rowVal() == null ? 0 : template.rowVal().length * 10)
                + items.size() * Math.max(64, template.numVars() * 8);
        StringBuilder sb = new StringBuilder(approx);
        sb.append("{\"op\":\"batch_lp\"");
        fieldInt(sb, "numVars", template.numVars());
        fieldInt(sb, "numRows", template.numRows());
        fieldDoubleArrayNullableInf(sb, "lb", template.lb());
        fieldDoubleArrayNullableInf(sb, "ub", template.ub());
        sb.append(",\"rowSense\":[");
        for (int i = 0; i < template.rowSense().length; i++) {
            if (i > 0) sb.append(',');
            appendString(sb, template.rowSense()[i].code);
        }
        sb.append(']');
        fieldDoubleArray(sb, "rhs", template.rhs());
        fieldIntArray(sb, "colPtr", template.colPtr(), false);
        fieldIntArray(sb, "rowIdx", template.rowIdx(), false);
        fieldDoubleArray(sb, "rowVal", template.rowVal());
        sb.append(",\"totalTimeLimitSec\":").append(totalTimeLimitSec);
        sb.append(",\"items\":[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            HighsProcessBridge.GenericSolveRequest it = items.get(i);
            sb.append("{\"timeLimitSec\":").append(it.timeLimitSec());
            fieldDoubleArray(sb, "obj", it.obj());
            if (!java.util.Arrays.equals(it.lb(), template.lb())) {
                fieldDoubleArrayNullableInf(sb, "lb", it.lb());
            }
            if (!java.util.Arrays.equals(it.ub(), template.ub())) {
                fieldDoubleArrayNullableInf(sb, "ub", it.ub());
            }
            sb.append('}');
        }
        sb.append("]}");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    static List<HighsProcessBridge.NativeSolution> readGenericHighsBatchLpResponse(byte[] utf8, int numVars) {
        Map<String, Object> m = asObj(parse(utf8));
        List<Object> raw = asList(m.get("results"));
        List<HighsProcessBridge.NativeSolution> out = new ArrayList<>(raw.size());
        for (Object item : raw) {
            out.add(readGenericHighsResponseMap(asObj(item), numVars));
        }
        return out;
    }

    static HighsProcessBridge.NativeSolution readGenericHighsResponse(byte[] utf8, int numVars) {
        return readGenericHighsResponseMap(asObj(parse(utf8)), numVars);
    }

    private static HighsProcessBridge.NativeSolution readGenericHighsResponseMap(Map<String, Object> m, int numVars) {
        String status = asStr(m.get("status"));
        boolean optimal = asBool(m.get("optimal"));
        boolean feasible = asBool(m.get("feasible"));
        Object objRaw = m.get("objective");
        double objective = (objRaw instanceof Number num) ? num.doubleValue() : Double.NaN;
        List<Object> valsRaw = asList(m.get("values"));
        double[] values = new double[numVars];
        for (int i = 0; i < Math.min(numVars, valsRaw.size()); i++) {
            if (valsRaw.get(i) instanceof Number num) {
                values[i] = num.doubleValue();
            }
        }
        return new HighsProcessBridge.NativeSolution(status, optimal, feasible, objective, values);
    }

    private static void field(StringBuilder sb, String key, String val, boolean first) {
        if (!first) sb.append(',');
        appendString(sb, key);
        sb.append(':');
        if (val == null) sb.append("null");
        else appendString(sb, val);
    }

    private static void fieldInt(StringBuilder sb, String key, int val) {
        sb.append(",\"").append(key).append("\":").append(val);
    }

    private static void fieldLong(StringBuilder sb, String key, long val) {
        sb.append(",\"").append(key).append("\":").append(val);
    }

    private static void fieldBool(StringBuilder sb, String key, boolean val) {
        sb.append(",\"").append(key).append("\":").append(val);
    }

    private static void fieldOptInt(StringBuilder sb, String key, Integer val) {
        if (val != null) sb.append(",\"").append(key).append("\":").append(val);
    }

    private static void fieldOptLong(StringBuilder sb, String key, Long val) {
        if (val != null) sb.append(",\"").append(key).append("\":").append(val);
    }

    private static void fieldOptBool(StringBuilder sb, String key, Boolean val) {
        if (val != null) sb.append(",\"").append(key).append("\":").append(val);
    }

    private static void fieldOptDouble(StringBuilder sb, String key, Double val) {
        if (val != null && Double.isFinite(val)) sb.append(",\"").append(key).append("\":").append(val);
    }

    private static void fieldIntArray(StringBuilder sb, String key, int[] arr, boolean first) {
        if (!first) sb.append(',');
        sb.append('"').append(key).append("\":[");
        if (arr != null) {
            for (int i = 0; i < arr.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(arr[i]);
            }
        }
        sb.append(']');
    }

    private static void fieldDoubleArray(StringBuilder sb, String key, double[] arr) {
        sb.append(",\"").append(key).append("\":[");
        if (arr != null) {
            for (int i = 0; i < arr.length; i++) {
                if (i > 0) sb.append(',');
                double v = arr[i];
                if (v == Math.rint(v) && Math.abs(v) < 1e15) {
                    sb.append((long) v);
                } else {
                    sb.append(v);
                }
            }
        }
        sb.append(']');
    }

    private static void fieldDoubleArrayNullableInf(StringBuilder sb, String key, double[] arr) {
        sb.append(",\"").append(key).append("\":[");
        if (arr != null) {
            for (int i = 0; i < arr.length; i++) {
                if (i > 0) sb.append(',');
                double v = arr[i];
                if (!Double.isFinite(v)) {
                    sb.append("null");
                } else if (v == Math.rint(v) && Math.abs(v) < 1e15) {
                    sb.append((long) v);
                } else {
                    sb.append(v);
                }
            }
        }
        sb.append(']');
    }

    private static void fieldBoolArray(StringBuilder sb, String key, boolean[] arr) {
        sb.append(",\"").append(key).append("\":[");
        if (arr != null) {
            for (int i = 0; i < arr.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(arr[i]);
            }
        }
        sb.append(']');
    }

    private static void appendString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static Object parse(byte[] utf8) {
        Parser p = new Parser(new String(utf8, StandardCharsets.UTF_8));
        Object value = p.readValue();
        p.skipWs();
        if (p.pos != p.s.length()) {
            throw new IllegalArgumentException("JSON 存在未解析尾部字符，pos=" + p.pos);
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObj(Object o) {
        if (!(o instanceof Map<?, ?> map)) throw new IllegalArgumentException("期望 JSON 对象");
        return (Map<String, Object>) map;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object o) {
        if (o == null) return List.of();
        if (!(o instanceof List<?> list)) throw new IllegalArgumentException("期望 JSON 数组");
        return (List<Object>) list;
    }

    private static String asStr(Object o) { return o == null ? null : (String) o; }
    private static int asInt(Object o) { return o == null ? 0 : ((Number) o).intValue(); }
    private static long asLong(Object o) { return o == null ? 0L : ((Number) o).longValue(); }
    private static boolean asBool(Object o) { return o != null && (Boolean) o; }
    private static Integer asOptInt(Object o) { return o == null ? null : ((Number) o).intValue(); }
    private static Long asOptLong(Object o) { return o == null ? null : ((Number) o).longValue(); }
    private static Boolean asOptBool(Object o) { return o == null ? null : (Boolean) o; }
    private static Double asOptDouble(Object o) { return o == null ? null : ((Number) o).doubleValue(); }

    private static int[] asIntArray(Object o) {
        List<Object> list = asList(o);
        int[] out = new int[list.size()];
        for (int i = 0; i < list.size(); i++) out[i] = asInt(list.get(i));
        return out;
    }

    private static final class Parser {
        final String s;
        int pos;

        Parser(String s) { this.s = s; }

        void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++;
                else break;
            }
        }

        Object readValue() {
            skipWs();
            if (pos >= s.length()) throw new IllegalArgumentException("JSON 意外结束");
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't' -> { expect("true"); yield Boolean.TRUE; }
                case 'f' -> { expect("false"); yield Boolean.FALSE; }
                case 'n' -> { expect("null"); yield null; }
                default -> readNumber();
            };
        }

        private Map<String, Object> readObject() {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return map; }
            while (true) {
                skipWs();
                String key = readString();
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') throw new IllegalArgumentException("JSON 缺少冒号");
                pos++;
                map.put(key, readValue());
                skipWs();
                if (pos >= s.length()) throw new IllegalArgumentException("JSON 对象未闭合");
                char sep = s.charAt(pos++);
                if (sep == '}') return map;
                if (sep != ',') throw new IllegalArgumentException("JSON 对象分隔符错误: " + sep);
            }
        }

        private List<Object> readArray() {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return list; }
            while (true) {
                list.add(readValue());
                skipWs();
                if (pos >= s.length()) throw new IllegalArgumentException("JSON 数组未闭合");
                char sep = s.charAt(pos++);
                if (sep == ']') return list;
                if (sep != ',') throw new IllegalArgumentException("JSON 数组分隔符错误: " + sep);
            }
        }

        private String readString() {
            if (s.charAt(pos++) != '"') throw new IllegalArgumentException("JSON 字符串缺少起始引号");
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw new IllegalArgumentException("JSON 转义不完整");
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            int code = Integer.parseInt(s.substring(pos, pos + 4), 16);
                            sb.append((char) code);
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("非法 JSON 转义: \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("JSON 字符串未闭合");
        }

        private Number readNumber() {
            int start = pos;
            if (s.charAt(pos) == '-') pos++;
            boolean floating = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c >= '0' && c <= '9') pos++;
                else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') { floating = true; pos++; }
                else break;
            }
            String token = s.substring(start, pos);
            return floating ? Double.valueOf(token) : Long.valueOf(token);
        }

        private void expect(String literal) {
            if (!s.startsWith(literal, pos)) throw new IllegalArgumentException("期望字面量 " + literal);
            pos += literal.length();
        }
    }
}
