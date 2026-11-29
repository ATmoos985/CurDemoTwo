package changyang.cut.apsmodule.generator.NewSolver.output;

import changyang.cut.apsmodule.service.CuttingInstruction;
import changyang.cut.apsmodule.service.StationAssignment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;

/**
 * 轻量级只读指令序列组统计工具（供内核适配层计算 PlanQuality 指标）。
 */
public final class SequenceGroupPostProcessor {

    public static final int SMALL_CAR_MAX_CARS = 5;

    public record GroupStats(int groups, int oddCarGroups, int oneCarGroups, int smallCarGroups) {
    }

    private SequenceGroupPostProcessor() {
    }

    public static GroupStats computeGroupStats(List<CuttingInstruction> instructions) {
        if (instructions == null || instructions.isEmpty()) {
            return new GroupStats(0, 0, 0, 0);
        }

        int groups = 0;
        int oddCarGroups = 0;
        int oneCarGroups = 0;
        int smallCarGroups = 0;
        String[] previousRollKeys = null;
        int currentRun = 0;

        for (CuttingInstruction instruction : instructions) {
            if (instruction == null
                    || instruction.getStationAssignments() == null
                    || instruction.getStationAssignments().isEmpty()
                    || instruction.getSubRolls() == null
                    || instruction.getSubRolls().isEmpty()) {
                continue;
            }
            for (List<StationAssignment> roll : simulateRolls(instruction)) {
                String[] currentRollKeys = sortedRollKeys(roll);
                if (previousRollKeys == null || !Arrays.equals(previousRollKeys, currentRollKeys)) {
                    if (currentRun > 0) {
                        groups++;
                        if (currentRun % 2 != 0) oddCarGroups++;
                        if (currentRun == 1) oneCarGroups++;
                        if (currentRun <= SMALL_CAR_MAX_CARS) smallCarGroups++;
                    }
                    currentRun = 1;
                } else {
                    currentRun++;
                }
                previousRollKeys = currentRollKeys;
            }
        }

        if (currentRun > 0) {
            groups++;
            if (currentRun % 2 != 0) oddCarGroups++;
            if (currentRun == 1) oneCarGroups++;
            if (currentRun <= SMALL_CAR_MAX_CARS) smallCarGroups++;
        }

        return new GroupStats(groups, oddCarGroups, oneCarGroups, smallCarGroups);
    }

    private static List<List<StationAssignment>> simulateRolls(CuttingInstruction instruction) {
        List<List<StationAssignment>> rolls = new ArrayList<>();
        Map<Integer, Queue<StationAssignment>> buckets = new LinkedHashMap<>();
        for (StationAssignment assignment : instruction.getStationAssignments()) {
            buckets.computeIfAbsent(assignment.getWidth(), ignored -> new LinkedList<>()).add(assignment);
        }
        int usageCount = instruction.getUsageCount();
        Map<Integer, Integer> subRolls = instruction.getSubRolls();
        for (int i = 0; i < usageCount; i++) {
            List<StationAssignment> rollAssignments = new ArrayList<>();
            for (Map.Entry<Integer, Integer> entry : subRolls.entrySet()) {
                Queue<StationAssignment> bucket = buckets.get(entry.getKey());
                for (int j = 0; j < entry.getValue(); j++) {
                    if (bucket != null && !bucket.isEmpty()) {
                        rollAssignments.add(bucket.poll());
                    }
                }
            }
            if (!rollAssignments.isEmpty()) {
                rolls.add(rollAssignments);
            }
        }
        return rolls;
    }

    private static String[] sortedRollKeys(List<StationAssignment> roll) {
        String[] keys = new String[roll.size()];
        for (int i = 0; i < roll.size(); i++) {
            StationAssignment assignment = roll.get(i);
            keys[i] = assignment.getWidth() + "_" + assignment.getMessageText();
        }
        if (keys.length > 1) {
            Arrays.sort(keys);
        }
        return keys;
    }
}
