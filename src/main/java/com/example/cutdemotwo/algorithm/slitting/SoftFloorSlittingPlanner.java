package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ComputationTimeout;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/** Exact-quantity physical seed across process groups, with one shared tail-roll budget. */
final class SoftFloorSlittingPlanner {
    private SoftFloorSlittingPlanner() {}

    record Group(List<SlittingProblem.Order> orders, HighsPatternEnumerator.TailBand band) {}
    record Solution(List<List<SlittingResult.Pattern>> patterns, List<Integer> bottlenecks,
                    int columns, int rollsLowerBound, boolean proven) {
        static Solution strictOnly(Set<Integer> bottlenecks) {
            return new Solution(List.of(), List.copyOf(bottlenecks), 0, 0, false);
        }

        boolean usesTail() {
            return !patterns.isEmpty();
        }
    }

    // The legacy main-band DFS adds one strip per frame; high-copy orders use the
    // existing count-by-width constrained planner instead.
    static boolean needsCountedEnumeration(SlittingProblem p) {
        if (p.softMinWidthMm() == null) return false;
        int narrowest = p.orders().stream().mapToInt(SlittingProblem.Order::widthMm).min().orElse(p.maxWidthMm());
        return p.maxWidthMm() / narrowest > 1024
                && p.orders().stream().mapToLong(SlittingProblem.Order::quantity).sum() > 1024;
    }

    static Solution solve(SlittingProblem p, HsSprSubSolver solver, long deadline) {
        if (p.softMinWidthMm() >= p.minWidthMm() || p.effectiveMaxTailRolls() == 0) return null;
        record ProcessKey(long lengthMm, String surfaceTreatment) {}
        var byProcess = new TreeMap<ProcessKey, List<SlittingProblem.Order>>(
                Comparator.comparingLong(ProcessKey::lengthMm).thenComparing(ProcessKey::surfaceTreatment));
        for (var o : p.orders()) {
            byProcess.computeIfAbsent(new ProcessKey(o.lengthMm(), o.surfaceTreatment()),
                    ignored -> new ArrayList<>()).add(o);
        }
        record MainGroup(List<SlittingProblem.Order> orders, HighsPatternEnumerator.EnumeratedPatterns main,
                         List<Integer> bottlenecks) {}
        List<MainGroup> mainGroups = new ArrayList<>();
        // One bounded attempt for all process groups; reserve most of the request for the chosen solver.
        long now = System.nanoTime();
        long strictDeadline = now + Math.min(TimeUnit.SECONDS.toNanos(8), Math.max(0, deadline - now) / 5);
        boolean allStrictAtLowerBound = true;
        var bottlenecks = new LinkedHashSet<Integer>();
        int areaLowerBound = 0;
        int distinct = p.maxDistinctWidths() == null ? 6 : p.maxDistinctWidths();
        for (var orders : byProcess.values()) {
            ComputationCancellation.check();
            var demand = new TreeMap<Integer, Integer>();
            for (var o : orders) {
                demand.merge(o.widthMm(), o.quantity(), Math::addExact);
            }
            int[] widths = demand.keySet().stream().mapToInt(Integer::intValue).toArray();
            int[] quantities = demand.values().stream().mapToInt(Integer::intValue).toArray();
            long netWidth = 0;
            for (int i = 0; i < widths.length; i++) {
                netWidth += (long) widths[i] * quantities[i];
            }
            int groupLowerBound = Math.toIntExact((netWidth + p.maxWidthMm() - 1) / p.maxWidthMm());
            areaLowerBound += groupLowerBound;
            var main = HighsPatternEnumerator.enumerate(widths, quantities, p.minWidthMm(), p.maxWidthMm(),
                    p.widthStepMm(), distinct, 0, false, HighsPatternEnumerator.DEFAULT_MAX_PATTERNS, deadline);
            if (main.truncated() || main.timedOut()) return null;
            var critical = SlittingWidthRangeProber.bottlenecks(main, solver, deadline);
            bottlenecks.addAll(critical);
            mainGroups.add(new MainGroup(orders, main, critical));
            if (allStrictAtLowerBound) {
                try {
                    allStrictAtLowerBound = reachesStrictLowerBound(main, groupLowerBound, solver, strictDeadline);
                } catch (ComputationTimeout timeout) {
                    allStrictAtLowerBound = false;
                }
            }
        }
        if (allStrictAtLowerBound) return Solution.strictOnly(bottlenecks);

        List<Group> groups = new ArrayList<>();
        int totalColumns = 0, totalWidths = 0, nonzeros = 0;
        boolean hasTail = false;
        for (var group : mainGroups) {
            var band = HighsPatternEnumerator.enumerateWithTailBand(group.main(), p.softMinWidthMm(), p.minWidthMm(),
                    p.widthStepMm(), distinct, 0, group.bottlenecks(), deadline);
            var ep = band.patterns();
            if (ep.timedOut() || ep.patternCount() == 0) return null;
            for (boolean flag : band.tailFlags()) {
                if (flag) {
                    nonzeros++;
                    hasTail = true;
                }
            }
            totalColumns = Math.addExact(totalColumns, ep.patternCount());
            totalWidths += ep.widthCount();
            nonzeros = Math.addExact(nonzeros, ep.nnz());
            groups.add(new Group(group.orders(), band));
        }
        if (!hasTail) return Solution.strictOnly(bottlenecks);
        if (System.nanoTime() >= deadline) return null;

        int[] colPtr = new int[totalColumns + 1];
        int[] rowIdx = new int[nonzeros];
        double[] rowVal = new double[nonzeros];
        double[] rhs = new double[totalWidths + 1];
        double[] obj = new double[totalColumns], ub = new double[totalColumns];
        int col = 0, pos = 0, offset = 0;
        for (Group group : groups) {
            var ep = group.band().patterns();
            for (int i = 0; i < ep.widthCount(); i++) {
                rhs[offset + i] = ep.demands()[i];
            }
            for (int j = 0; j < ep.patternCount(); j++, col++) {
                colPtr[col] = pos;
                int cap = Integer.MAX_VALUE;
                for (int k = ep.colPtr()[j]; k < ep.colPtr()[j + 1]; k++) {
                    int i = ep.rowIdx()[k], count = ep.rowVal()[k];
                    rowIdx[pos] = offset + i;
                    rowVal[pos++] = count;
                    cap = Math.min(cap, ep.demands()[i] / count);
                }
                boolean tail = group.band().tailFlags()[j];
                if (tail) {
                    rowIdx[pos] = totalWidths;
                    rowVal[pos++] = 1;
                }
                ub[col] = tail ? Math.min(cap, p.effectiveMaxTailRolls()) : cap;
                // With integer rolls, one saved roll dominates every possible change in tail rolls.
                obj[col] = p.effectiveMaxTailRolls() + 1 + (tail ? 1 : 0);
            }
            offset += ep.widthCount();
        }
        colPtr[col] = pos;
        rhs[totalWidths] = p.effectiveMaxTailRolls();
        var sense = new HsSprSubSolver.RowSense[rhs.length];
        Arrays.fill(sense, HsSprSubSolver.RowSense.EQ);
        sense[totalWidths] = HsSprSubSolver.RowSense.LE;
        boolean[] integer = new boolean[col];
        Arrays.fill(integer, true);
        long budget = Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
        var model = new HsSprSubSolver.MipModel(col, rhs.length, obj, new double[col], ub, integer, sense, rhs,
                colPtr, rowIdx, rowVal, null, 2000, budget);
        // Keep time for strict optimization if the joint MIP also finds a zero-tail seed.
        long reserve = budget / 2;
        long seedDeadline = deadline - TimeUnit.MILLISECONDS.toNanos(reserve);
        HsSprSubSolver.MipResult seed;
        try {
            seed = solver.solveMip(model, seedDeadline);
        } catch (ComputationTimeout timeout) {
            return null;
        }
        if (!seed.feasible()) return null;
        // Only paid tail columns require the restricted seed sequence optimizer.
        boolean usesTail = false;
        col = 0;
        for (Group group : groups) {
            for (boolean tail : group.band().tailFlags()) {
                if (tail && Math.round(seed.values()[col]) > 0) usesTail = true;
                col++;
            }
        }
        if (!usesTail) return Solution.strictOnly(bottlenecks);

        int rolls = 0;
        col = 0;
        List<List<SlittingResult.Pattern>> patterns = new ArrayList<>();
        for (Group group : groups) {
            var ep = group.band().patterns();
            int[] counts = new int[ep.patternCount()];
            for (int j = 0; j < counts.length; j++) {
                counts[j] = Math.toIntExact(Math.round(seed.values()[col++]));
                rolls = Math.addExact(rolls, counts[j]);
            }
            patterns.add(HsSprSequenceOptimizer.sequenceSoftFloorSeed(p, group.orders(), ep, counts, solver, deadline));
        }
        // A targeted tail pool is a restricted domain. Only the area bound certifies the
        // roll count over every admissible pattern, including columns omitted from this pool.
        return new Solution(patterns, List.copyOf(bottlenecks), totalColumns, areaLowerBound, rolls == areaLowerBound);
    }

    /** A verified integer solution at this group's area lower bound makes tail columns unnecessary. */
    private static boolean reachesStrictLowerBound(HighsPatternEnumerator.EnumeratedPatterns main, int cars,
                                                  HsSprSubSolver solver, long deadline) {
        int columnCount = main.patternCount();
        if (columnCount < 128 || TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()) < 1500) return false;
        int widths = main.widthCount();
        int[] columnPtr = new int[columnCount + 1];
        int[] rows = new int[main.nnz() + columnCount];
        double[] values = new double[rows.length];
        double[] capacity = new double[columnCount];
        int entries = 0;
        for (int j = 0; j < columnCount; j++) {
            columnPtr[j] = entries;
            int cap = Integer.MAX_VALUE;
            for (int k = main.colPtr()[j]; k < main.colPtr()[j + 1]; k++) {
                int width = main.rowIdx()[k], count = main.rowVal()[k];
                rows[entries] = width;
                values[entries++] = count;
                cap = Math.min(cap, main.demands()[width] / count);
            }
            capacity[j] = cap;
            rows[entries] = widths;
            values[entries++] = 1;
        }
        columnPtr[columnCount] = entries;
        var sense = new HsSprSubSolver.RowSense[widths + 1];
        Arrays.fill(sense, HsSprSubSolver.RowSense.EQ);
        double[] rhs = new double[widths + 1];
        for (int i = 0; i < widths; i++) rhs[i] = main.demands()[i];
        rhs[widths] = cars;
        // Round a sparse LP basis, then repair just the remaining demand at the same exact roll count.
        var random = new java.util.SplittableRandom(202705L);
        for (int attempt = 0; attempt < 5; attempt++) {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining < 1500) break;
            double[] obj = new double[columnCount];
            for (int j = 0; j < columnCount; j++) {
                obj[j] = random.nextDouble();
            }
            var lp = new HsSprSubSolver.LpModel(columnCount, rhs.length, obj, new double[columnCount], capacity,
                    sense, rhs, columnPtr, rows, values);
            var relaxed = solver.solveLp(lp, deadline);
            if (!relaxed.feasible()) return false;
            double[] residual = rhs.clone();
            double[] remainingCapacity = capacity.clone();
            for (int j = 0; j < columnCount; j++) {
                int fixed = (int) Math.floor(relaxed.values()[j] + 1e-7);
                remainingCapacity[j] -= fixed;
                for (int k = columnPtr[j]; k < columnPtr[j + 1]; k++) {
                    residual[rows[k]] -= values[k] * fixed;
                }
            }
            if (Arrays.stream(residual).allMatch(value -> value == 0)) return true;
            int[] repairPtr = new int[columnCount + 1];
            int[] repairRows = new int[entries];
            double[] repairValues = new double[entries];
            double[] repairUpper = new double[columnCount];
            int repairColumns = 0, repairEntries = 0;
            for (int j = 0; j < columnCount; j++) {
                double cap = remainingCapacity[j];
                for (int k = columnPtr[j]; k < columnPtr[j + 1]; k++) {
                    cap = Math.min(cap, Math.floor(residual[rows[k]] / values[k]));
                }
                if (cap < 1) continue;
                repairUpper[repairColumns] = cap;
                repairPtr[repairColumns++] = repairEntries;
                for (int k = columnPtr[j]; k < columnPtr[j + 1]; k++) {
                    repairRows[repairEntries] = rows[k];
                    repairValues[repairEntries++] = values[k];
                }
            }
            if (repairColumns == 0) continue;
            repairPtr[repairColumns] = repairEntries;
            boolean[] integral = new boolean[repairColumns];
            Arrays.fill(integral, true);
            var repair = new HsSprSubSolver.MipModel(repairColumns, rhs.length, new double[repairColumns], new double[repairColumns],
                    Arrays.copyOf(repairUpper, repairColumns), integral, sense, residual, Arrays.copyOf(repairPtr, repairColumns + 1),
                    Arrays.copyOf(repairRows, repairEntries), Arrays.copyOf(repairValues, repairEntries), null, 100, Math.min(1200, remaining / 4));
            var answer = solver.solveMip(repair, deadline);
            if (!answer.feasible()) continue;
            for (int j = 0; j < repairColumns; j++) {
                long count = Math.round(answer.values()[j]);
                for (int k = repairPtr[j]; k < repairPtr[j + 1]; k++) {
                    residual[repairRows[k]] -= count * repairValues[k];
                }
            }
            if (Arrays.stream(residual).allMatch(value -> value == 0)) return true;
        }
        return false;
    }

    static SlittingResult summarize(SlittingProblem p, SlittingResult result, List<Integer> bottlenecks) {
        if (p.softMinWidthMm() == null) return result;
        int tailRolls = 0, tailPatterns = 0, effective = p.minWidthMm();
        for (var pattern : result.patterns()) {
            if (!p.hasCandidateRollWidths() && pattern.rollWidthMm() < p.minWidthMm()) {
                effective = Math.min(effective, pattern.rollWidthMm());
                tailRolls = Math.addExact(tailRolls, pattern.repetitions());
                tailPatterns++;
            }
        }
        var adapted = result.withRangeAdaptation(new SlittingResult.RangeAdaptationSummary(p.minWidthMm(), effective,
                p.softMinWidthMm(), tailRolls, tailPatterns, bottlenecks));
        SlittingValidation.validateResult(p, adapted);
        return adapted;
    }
}
