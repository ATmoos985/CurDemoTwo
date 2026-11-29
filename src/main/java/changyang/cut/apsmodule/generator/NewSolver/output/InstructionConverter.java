package changyang.cut.apsmodule.generator.NewSolver.output;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverParameters;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.service.CuttingInstruction;
import changyang.cut.apsmodule.service.SolverOrderItem;
import changyang.cut.apsmodule.service.StationAssignment;
import changyang.cut.apsmodule.util.OrderAssignmentOptimizer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 将选定物理花型方案确定性地转换为可执行分切指令，并执行严格的需求守恒校验与再平衡。
 */
public class InstructionConverter {

    private static final Logger log = LoggerFactory.getLogger(InstructionConverter.class);

    private final SolverParameters params;

    public InstructionConverter(SolverParameters params) {
        this.params = params;
    }

    public List<CuttingInstruction> convert(
            Map<PatternCandidate, Integer> solution,
            String groupKey,
            List<SolverOrderItem> groupItems,
            Map<Integer, Integer> demands) {
        if (solution == null || solution.isEmpty()) {
            return List.of();
        }
        boolean optimizedAssignment = params.isUseOptimizedAssignment();
        List<CuttingInstruction> instructions = buildGreedyInstructions(
                solution, groupKey, groupItems, optimizedAssignment, true);
        if (!isComplete(instructions, groupItems, demands) && optimizedAssignment) {
            log.warn("Optimized assignment failed conservation for group {}; falling back to simple deterministic assignment",
                    groupKey);
            instructions = buildGreedyInstructions(solution, groupKey, groupItems, false, true);
        }
        if (!isComplete(instructions, groupItems, demands)) {
            log.warn("Instruction conversion rejected because assignment conservation failed for group {}", groupKey);
            return List.of();
        }
        return instructions;
    }

    private List<CuttingInstruction> buildGreedyInstructions(
            Map<PatternCandidate, Integer> solution,
            String groupKey,
            List<SolverOrderItem> groupItems,
            boolean optimizedAssignment,
            boolean rebalance) {
        List<CuttingInstruction> instructions = new ArrayList<>();
        Map<Integer, List<SolverOrderItem>> widthToItems = groupItems.stream()
                .collect(Collectors.groupingBy(
                        SolverOrderItem::getWidth,
                        LinkedHashMap::new,
                        Collectors.toList()));

        Map<String, Integer> remainingDemands = new HashMap<>();
        for (SolverOrderItem item : groupItems) {
            remainingDemands.merge(demandKey(item.getWidth(), item.getMessageText()), item.getDemand(), Integer::sum);
        }

        List<Map.Entry<PatternCandidate, Integer>> orderedSolution = solution.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue() > 0)
                .sorted(Comparator
                        .comparingInt((Map.Entry<PatternCandidate, Integer> entry) -> entry.getKey().getRollWidth())
                        .thenComparing(entry -> entry.getKey().signature()))
                .toList();

        for (Map.Entry<PatternCandidate, Integer> entry : orderedSolution) {
            PatternCandidate pattern = entry.getKey();
            int usageCount = entry.getValue();

            CuttingInstruction instruction = new CuttingInstruction();
            instruction.setGroupKey(groupKey);
            instruction.setRollWidth(pattern.getRollWidth());
            instruction.setSubRolls(new LinkedHashMap<>(pattern.getPattern()));
            instruction.setUsageCount(usageCount);
            instruction.setPatternWidth(pattern.getPatternWidth());
            instruction.setWaste(params.getTotalWidth() - pattern.getPatternWidth());

            if (!groupItems.isEmpty()) {
                SolverOrderItem sample = groupItems.get(0);
                instruction.setLength(sample.getLength());
                instruction.setSurfaceTreatment(sample.getSurfaceTreatment());
                instruction.setThickness(sample.getThickness());
            }

            List<StationAssignment> assignments;
            if (optimizedAssignment) {
                assignments = OrderAssignmentOptimizer.buildTupleBlockAssignments(
                        pattern.getPattern(), usageCount, groupItems, remainingDemands,
                        OrderAssignmentOptimizer.GreedyStrategy.BATCH_FIRST);
            } else {
                assignments = buildSimpleAssignments(pattern, usageCount, widthToItems, remainingDemands);
            }

            instruction.setStationAssignments(assignments);
            instructions.add(instruction);
        }

        if (rebalance) {
            rebalanceAssignments(instructions, groupItems);
        }
        return instructions;
    }

    private List<StationAssignment> buildSimpleAssignments(
            PatternCandidate pattern,
            int usageCount,
            Map<Integer, List<SolverOrderItem>> widthToItems,
            Map<String, Integer> remainingDemands) {
        List<StationAssignment> assignments = new ArrayList<>();
        for (Map.Entry<Integer, Integer> subRoll : pattern.getPattern().entrySet()) {
            int width = subRoll.getKey();
            int totalNeeded = subRoll.getValue() * usageCount;
            List<SolverOrderItem> items = widthToItems.getOrDefault(width, Collections.emptyList());

            int remaining = totalNeeded;
            for (SolverOrderItem item : items) {
                if (remaining <= 0) {
                    break;
                }
                String key = demandKey(width, item.getMessageText());
                int itemRemaining = remainingDemands.getOrDefault(key, 0);
                if (itemRemaining <= 0) {
                    continue;
                }
                int allocated = Math.min(remaining, itemRemaining);
                for (int i = 0; i < allocated; i++) {
                    assignments.add(new StationAssignment(width, item.getMessageText()));
                }
                remaining -= allocated;
                remainingDemands.put(key, itemRemaining - allocated);
            }

            if (remaining > 0 && !items.isEmpty()) {
                SolverOrderItem fallback = items.get(0);
                for (int i = 0; i < remaining; i++) {
                    assignments.add(new StationAssignment(width, fallback.getMessageText()));
                }
            }
        }
        return assignments;
    }

    private boolean isComplete(
            List<CuttingInstruction> instructions,
            List<SolverOrderItem> groupItems,
            Map<Integer, Integer> demands) {
        if (instructions == null || instructions.isEmpty()) {
            return false;
        }
        Map<String, Integer> assigned = countAssignmentsByDemandKey(instructions);
        Map<String, Integer> demanded = new HashMap<>();
        for (SolverOrderItem item : groupItems) {
            demanded.merge(demandKey(item.getWidth(), item.getMessageText()), item.getDemand(), Integer::sum);
        }
        for (Map.Entry<String, Integer> demand : demanded.entrySet()) {
            if (assigned.getOrDefault(demand.getKey(), 0) < demand.getValue()) {
                return false;
            }
        }

        Map<Integer, Integer> producedByWidth = new HashMap<>();
        for (CuttingInstruction instruction : instructions) {
            if (instruction.getSubRolls() == null || instruction.getStationAssignments() == null) {
                return false;
            }
            int stationsPerRoll = instruction.getSubRolls().values().stream().mapToInt(Integer::intValue).sum();
            if (instruction.getStationAssignments().size() != stationsPerRoll * instruction.getUsageCount()) {
                return false;
            }
            Map<Integer, Long> assignedByWidth = instruction.getStationAssignments().stream()
                    .collect(Collectors.groupingBy(StationAssignment::getWidth, Collectors.counting()));
            for (Map.Entry<Integer, Integer> cut : instruction.getSubRolls().entrySet()) {
                long expected = (long) cut.getValue() * instruction.getUsageCount();
                if (assignedByWidth.getOrDefault(cut.getKey(), 0L) != expected) {
                    return false;
                }
                producedByWidth.merge(cut.getKey(), (int) expected, Integer::sum);
            }
        }
        for (Map.Entry<Integer, Integer> demand : demands.entrySet()) {
            if (producedByWidth.getOrDefault(demand.getKey(), 0) < demand.getValue()) {
                return false;
            }
        }
        return true;
    }

    private void rebalanceAssignments(List<CuttingInstruction> instructions, List<SolverOrderItem> groupItems) {
        Map<String, Integer> demandByKey = new HashMap<>();
        for (SolverOrderItem item : groupItems) {
            demandByKey.merge(demandKey(item.getWidth(), item.getMessageText()), item.getDemand(), Integer::sum);
        }
        Map<String, Integer> allocatedByKey = countAssignmentsByDemandKey(instructions);

        Map<String, Integer> overByKey = new HashMap<>();
        Map<String, Integer> underByKey = new HashMap<>();
        for (Map.Entry<String, Integer> entry : demandByKey.entrySet()) {
            int diff = allocatedByKey.getOrDefault(entry.getKey(), 0) - entry.getValue();
            if (diff > 0) {
                overByKey.put(entry.getKey(), diff);
            } else if (diff < 0) {
                underByKey.put(entry.getKey(), -diff);
            }
        }
        if (overByKey.isEmpty() || underByKey.isEmpty()) {
            return;
        }

        Map<Integer, List<String>> messagesByWidth = new HashMap<>();
        for (SolverOrderItem item : groupItems) {
            messagesByWidth.computeIfAbsent(item.getWidth(), ignored -> new ArrayList<>()).add(item.getMessageText());
        }
        for (Map.Entry<Integer, List<String>> entry : messagesByWidth.entrySet()) {
            int width = entry.getKey();
            List<String> uniqueMessages = new ArrayList<>(new LinkedHashSet<>(entry.getValue()));
            List<String> overMessages = new ArrayList<>();
            List<String> underMessages = new ArrayList<>();
            for (String msg : uniqueMessages) {
                String key = demandKey(width, msg);
                if (overByKey.containsKey(key)) {
                    overMessages.add(msg);
                }
                if (underByKey.containsKey(key)) {
                    underMessages.add(msg);
                }
            }
            for (String overMsg : overMessages) {
                String overKey = demandKey(width, overMsg);
                int overAmount = overByKey.getOrDefault(overKey, 0);
                for (String underMsg : underMessages) {
                    if (overAmount <= 0) {
                        break;
                    }
                    String underKey = demandKey(width, underMsg);
                    int underAmount = underByKey.getOrDefault(underKey, 0);
                    int transfer = Math.min(overAmount, underAmount);
                    if (transfer <= 0) {
                        continue;
                    }
                    int transferred = transferAssignments(instructions, width, overMsg, underMsg, transfer);
                    overAmount -= transferred;
                    overByKey.put(overKey, overAmount);
                    underByKey.put(underKey, underAmount - transferred);
                }
            }
        }
    }

    private int transferAssignments(
            List<CuttingInstruction> instructions,
            int width,
            String fromMessage,
            String toMessage,
            int count) {
        int transferred = 0;
        for (int idx = instructions.size() - 1; idx >= 0 && transferred < count; idx--) {
            List<StationAssignment> assignments = instructions.get(idx).getStationAssignments();
            if (assignments == null) {
                continue;
            }
            for (int i = assignments.size() - 1; i >= 0 && transferred < count; i--) {
                StationAssignment assignment = assignments.get(i);
                if (assignment.getWidth() == width && Objects.equals(fromMessage, assignment.getMessageText())) {
                    assignments.set(i, new StationAssignment(width, toMessage));
                    transferred++;
                }
            }
        }
        return transferred;
    }

    private static Map<String, Integer> countAssignmentsByDemandKey(List<CuttingInstruction> instructions) {
        Map<String, Integer> counts = new HashMap<>();
        for (CuttingInstruction instruction : instructions) {
            if (instruction.getStationAssignments() == null) {
                continue;
            }
            for (StationAssignment assignment : instruction.getStationAssignments()) {
                counts.merge(demandKey(assignment.getWidth(), assignment.getMessageText()), 1, Integer::sum);
            }
        }
        return counts;
    }

    private static String demandKey(int width, String messageText) {
        return width + "|" + Objects.toString(messageText, "");
    }
}
