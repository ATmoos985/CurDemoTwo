package com.example.cutdemotwo.algorithm.slitting;

import changyang.cut.apsmodule.service.SolverOrderItem;
import changyang.cut.apsmodule.service.StationAssignment;
import changyang.cut.apsmodule.util.OrderAssignmentOptimizer;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一维搭切统一逐车序号组统计器（零 Spring / Jackson 3 依赖）。
 * <p>
 * 规则与内核 {@code SequenceGroupPostProcessor} 完全同源：
 * 按最终上机刀组顺序将连续具有相同「幅宽 + 订单序号」工位配置的车次合并为 1 个序号组，
 * 同宽多单刀组复用 {@link OrderAssignmentOptimizer#buildTupleBlockAssignments} 进行整车批量打包，
 * 统一统计总序号组数、涉及订单序号数、奇数车、1 车与零碎（&lt; 4 车）序号组数。
 */
final class SlittingSequenceGroupSupport {
    static final int SMALL_CAR_THRESHOLD = 4;

    private SlittingSequenceGroupSupport() {}

    static SlittingResult.SequenceGroupSummary computeSummary(
            SlittingProblem problem,
            List<SlittingResult.Pattern> orderedPatterns,
            List<SlittingResult.Fulfillment> fulfillment
    ) {
        if (orderedPatterns == null || orderedPatterns.isEmpty()) {
            return new SlittingResult.SequenceGroupSummary(0, 0, 0, 0, 0);
        }

        Map<String, Integer> orderWidthById = new HashMap<>();
        if (problem != null && problem.orders() != null) {
            for (SlittingProblem.Order o : problem.orders()) {
                if (o.id() != null) {
                    orderWidthById.put(o.id(), o.widthMm());
                }
            }
        }

        RunAccumulator acc = new RunAccumulator();
        for (SlittingResult.Pattern pat : orderedPatterns) {
            int reps = pat.repetitions();
            if (reps <= 0 || pat.stations().isEmpty()) {
                continue;
            }
            if (pat.sequenceBlocks() != null && !pat.sequenceBlocks().isEmpty()) {
                for (SlittingResult.SequenceBlock block : pat.sequenceBlocks()) {
                    if (block.repetitions() <= 0 || block.perRollAllocations().isEmpty()) {
                        continue;
                    }
                    String[] blockKeys = buildBlockRollKeys(pat, block, orderWidthById);
                    acc.pushRun(blockKeys, block.repetitions());
                }
                continue;
            }

            Map<Integer, List<SlittingResult.Allocation>> byWidth = groupAllocationsByWidth(pat, orderWidthById);
            boolean hasMultiOrderSameWidth = byWidth.values().stream().anyMatch(list -> list.size() > 1);

            if (!hasMultiOrderSameWidth) {
                String[] uniformKeys = buildUniformRollKeys(pat, byWidth);
                acc.pushRun(uniformKeys, reps);
                continue;
            }

            List<String[]> perRollKeys = simulateMultiOrderPatternRolls(pat, byWidth);
            for (String[] rollKeys : perRollKeys) {
                acc.pushRun(rollKeys, 1);
            }
        }

        int distinctOrderCount = 0;
        if (fulfillment != null) {
            for (SlittingResult.Fulfillment f : fulfillment) {
                if (f.produced() > 0) {
                    distinctOrderCount++;
                }
            }
        }
        return acc.finish(distinctOrderCount);
    }

    private static Map<Integer, List<SlittingResult.Allocation>> groupAllocationsByWidth(
            SlittingResult.Pattern pat,
            Map<String, Integer> orderWidthById
    ) {
        Map<Integer, List<SlittingResult.Allocation>> byWidth = new LinkedHashMap<>();
        if (pat.allocations() != null) {
            for (SlittingResult.Allocation alloc : pat.allocations()) {
                if (alloc.quantity() <= 0) continue;
                Integer width = orderWidthById.get(alloc.orderId());
                if (width == null && pat.stations().size() == 1) {
                    width = pat.stations().get(0).widthMm();
                }
                if (width != null) {
                    byWidth.computeIfAbsent(width, k -> new ArrayList<>()).add(alloc);
                }
            }
        }
        return byWidth;
    }

    private static String[] buildUniformRollKeys(
            SlittingResult.Pattern pat,
            Map<Integer, List<SlittingResult.Allocation>> byWidth
    ) {
        int totalStrips = pat.stations().stream().mapToInt(SlittingResult.Station::countPerRepetition).sum();
        String[] keys = new String[totalStrips];
        int idx = 0;
        for (SlittingResult.Station st : pat.stations()) {
            List<SlittingResult.Allocation> list = byWidth.get(st.widthMm());
            String orderId = (list != null && !list.isEmpty()) ? list.get(0).orderId() : ("W" + st.widthMm());
            String key = st.widthMm() + "|" + orderId;
            for (int c = 0; c < st.countPerRepetition(); c++) {
                keys[idx++] = key;
            }
        }
        if (keys.length > 1) {
            Arrays.sort(keys);
        }
        return keys;
    }

    private static String[] buildBlockRollKeys(
            SlittingResult.Pattern pat,
            SlittingResult.SequenceBlock block,
            Map<String, Integer> orderWidthById
    ) {
        int fallbackWidth = pat.stations().size() == 1 ? pat.stations().get(0).widthMm() : 0;
        int totalStrips = 0;
        for (SlittingResult.Allocation alloc : block.perRollAllocations()) {
            totalStrips += Math.max(0, alloc.quantity());
        }
        String[] keys = new String[totalStrips];
        int idx = 0;
        for (SlittingResult.Allocation alloc : block.perRollAllocations()) {
            if (alloc.quantity() <= 0) {
                continue;
            }
            Integer width = orderWidthById.get(alloc.orderId());
            int resolvedWidth = width != null ? width : fallbackWidth;
            String key = resolvedWidth + "|" + alloc.orderId();
            for (int c = 0; c < alloc.quantity(); c++) {
                keys[idx++] = key;
            }
        }
        if (keys.length > 1) {
            Arrays.sort(keys);
        }
        return keys;
    }

    private static List<String[]> simulateMultiOrderPatternRolls(
            SlittingResult.Pattern pat,
            Map<Integer, List<SlittingResult.Allocation>> byWidth
    ) {
        Map<Integer, Integer> patternMap = new LinkedHashMap<>();
        int totalStrips = 0;
        for (SlittingResult.Station st : pat.stations()) {
            patternMap.put(st.widthMm(), st.countPerRepetition());
            totalStrips += st.countPerRepetition();
        }

        List<SolverOrderItem> items = new ArrayList<>();
        Map<String, Integer> remainingDemands = new HashMap<>();
        for (Map.Entry<Integer, List<SlittingResult.Allocation>> entry : byWidth.entrySet()) {
            int w = entry.getKey();
            for (SlittingResult.Allocation alloc : entry.getValue()) {
                SolverOrderItem item = new SolverOrderItem();
                item.setWidth(w);
                item.setMessageText(alloc.orderId());
                item.setDemand(alloc.quantity());
                items.add(item);
                remainingDemands.put(w + "|" + alloc.orderId(), alloc.quantity());
            }
        }

        List<StationAssignment> assignments = OrderAssignmentOptimizer.buildTupleBlockAssignments(
                patternMap, pat.repetitions(), items, remainingDemands,
                OrderAssignmentOptimizer.GreedyStrategy.BATCH_FIRST);

        Map<Integer, Deque<String>> queues = new LinkedHashMap<>();
        if (assignments != null) {
            for (StationAssignment a : assignments) {
                queues.computeIfAbsent(a.getWidth(), k -> new ArrayDeque<>()).addLast(a.getMessageText());
            }
        }

        // 安全兜底：确保每个宽度队列条数严格等于 countPerRepetition * repetitions
        for (SlittingResult.Station st : pat.stations()) {
            Deque<String> q = queues.computeIfAbsent(st.widthMm(), k -> new ArrayDeque<>());
            int needed = st.countPerRepetition() * pat.repetitions();
            if (q.size() < needed) {
                q.clear();
                List<SlittingResult.Allocation> allocs = byWidth.getOrDefault(st.widthMm(), List.of());
                for (SlittingResult.Allocation alloc : allocs) {
                    for (int k = 0; k < alloc.quantity() && q.size() < needed; k++) {
                        q.addLast(alloc.orderId());
                    }
                }
                String fallbackOrder = !allocs.isEmpty() ? allocs.get(0).orderId() : ("W" + st.widthMm());
                while (q.size() < needed) {
                    q.addLast(fallbackOrder);
                }
            }
        }

        List<String[]> rolls = new ArrayList<>(pat.repetitions());
        for (int r = 0; r < pat.repetitions(); r++) {
            String[] keys = new String[totalStrips];
            int idx = 0;
            for (SlittingResult.Station st : pat.stations()) {
                Deque<String> q = queues.get(st.widthMm());
                for (int c = 0; c < st.countPerRepetition(); c++) {
                    String orderId = (q != null && !q.isEmpty()) ? q.pollFirst() : ("W" + st.widthMm());
                    keys[idx++] = st.widthMm() + "|" + orderId;
                }
            }
            if (keys.length > 1) {
                Arrays.sort(keys);
            }
            rolls.add(keys);
        }
        return rolls;
    }

    private static final class RunAccumulator {
        private String[] prevKeys;
        private int currentRun;
        private int groups;
        private int odd;
        private int one;
        private int small;

        void pushRun(String[] keys, int count) {
            if (count <= 0) return;
            if (prevKeys != null && Arrays.equals(prevKeys, keys)) {
                currentRun += count;
            } else {
                flush();
                prevKeys = keys;
                currentRun = count;
            }
        }

        private void flush() {
            if (currentRun <= 0) return;
            groups++;
            if ((currentRun & 1) != 0) odd++;
            if (currentRun == 1) one++;
            if (currentRun < SMALL_CAR_THRESHOLD) small++;
            currentRun = 0;
        }

        SlittingResult.SequenceGroupSummary finish(int distinctOrderCount) {
            flush();
            return new SlittingResult.SequenceGroupSummary(groups, distinctOrderCount, odd, one, small);
        }
    }
}
