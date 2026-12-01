package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.slitting.HighsPatternEnumerator.EnumeratedPatterns;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Continuous roll-count relaxation; both engines receive the same sparse matrix. */
final class SlittingProbeLp {
    private static final double PRICE_BOUND = 1e7;

    private SlittingProbeLp() {}

    record Estimate(Boolean feasible, double rolls, List<Integer> bottlenecks) {}

    static Estimate evaluate(EnumeratedPatterns pool, HsSprSubSolver solver, long deadline, boolean diagnose) {
        List<Integer> missing = missingWidths(pool);
        if (!missing.isEmpty()) return new Estimate(false, 0, missing);

        if (diagnose) {
            // An interior optimum of the roll-count dual proves primal feasibility
            // and supplies all shadow prices with one backend round trip.
            var prices = dual(pool, solver, deadline, false);
            if (prices != null && prices.optimal() && Arrays.stream(prices.values())
                    .allMatch(y -> Math.abs(y) < PRICE_BOUND - 1)) {
                return new Estimate(true, -prices.objective(), rankedWidths(pool, prices));
            }
        }
        int n = pool.patternCount(), m = pool.widthCount();
        var senses = new HsSprSubSolver.RowSense[m];
        Arrays.fill(senses, HsSprSubSolver.RowSense.EQ);
        double[] obj = new double[n], ub = new double[n];
        Arrays.fill(obj, 1);
        Arrays.fill(ub, Arrays.stream(pool.demands()).sum());
        var model = new HsSprSubSolver.LpModel(n, m, obj, new double[n], ub, senses,
                Arrays.stream(pool.demands()).asDoubleStream().toArray(), pool.colPtr(), pool.rowIdx(),
                Arrays.stream(pool.rowVal()).asDoubleStream().toArray());
        var result = solver.solveLp(model, deadline);
        if (result.optimal()) {
            return new Estimate(true, result.objective(),
                    diagnose ? rankedWidths(pool, dual(pool, solver, deadline, false)) : List.of());
        }
        // A solver stop or numerical error is not proof of infeasibility. A positive
        // separating dual ray proves A*x=d, x>=0 impossible even when every row is covered.
        var certificate = dual(pool, solver, deadline, true);
        if (certificate != null && certificate.feasible() && certificate.objective() < -1e-6) {
            return new Estimate(false, 0, rankedWidths(pool, certificate));
        }
        return new Estimate(null, 0, List.of());
    }

    static List<Integer> bottlenecks(EnumeratedPatterns pool, HsSprSubSolver solver, long deadline) {
        var missing = missingWidths(pool);
        if (!missing.isEmpty()) return missing;
        var separation = dual(pool, solver, deadline, true);
        if (separation != null && separation.feasible() && separation.objective() < -1e-6) {
            return rankedWidths(pool, separation);
        }
        return rankedWidths(pool, dual(pool, solver, deadline, false));
    }

    private static List<Integer> missingWidths(EnumeratedPatterns pool) {
        boolean[] covered = new boolean[pool.widthCount()];
        for (int row : pool.rowIdx()) covered[row] = true;
        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < covered.length && missing.size() < 3; i++) {
            if (!covered[i]) missing.add(pool.widths()[i]);
        }
        return missing;
    }

    private static List<Integer> rankedWidths(EnumeratedPatterns p, HsSprSubSolver.LpResult dual) {
        if (dual == null || !dual.optimal()) return List.of();
        return java.util.stream.IntStream.range(0, p.widthCount()).boxed()
                .filter(i -> dual.values()[i] > 1e-8)
                .sorted(Comparator.<Integer>comparingDouble(i -> -dual.values()[i])
                        .thenComparingInt(i -> p.widths()[i]))
                .limit(3).map(i -> p.widths()[i]).toList();
    }

    /** max demand·price, A'price <= 1 (roll count) or <= 0 (Farkas separation). */
    private static HsSprSubSolver.LpResult dual(EnumeratedPatterns p, HsSprSubSolver solver,
            long deadline, boolean separation) {
        if (System.nanoTime() >= deadline) return null;
        int n = p.patternCount(), m = p.widthCount();
        int[] ptr = new int[m + 1];
        for (int i : p.rowIdx()) ptr[i + 1]++;
        for (int i = 1; i <= m; i++) ptr[i] += ptr[i - 1];
        int[] next = ptr.clone(), rows = new int[p.nnz()];
        double[] values = new double[p.nnz()];
        for (int j = 0; j < n; j++) {
            for (int k = p.colPtr()[j]; k < p.colPtr()[j + 1]; k++) {
                int pos = next[p.rowIdx()[k]]++;
                rows[pos] = j;
                values[pos] = p.rowVal()[k];
            }
        }
        var senses = new HsSprSubSolver.RowSense[n];
        Arrays.fill(senses, HsSprSubSolver.RowSense.LE);
        double[] rhs = new double[n], lower = new double[m], upper = new double[m];
        Arrays.fill(rhs, separation ? 0 : 1);
        Arrays.fill(lower, separation ? -1.0 : -PRICE_BOUND);
        Arrays.fill(upper, separation ? 1.0 : PRICE_BOUND);
        var model = new HsSprSubSolver.LpModel(m, n,
                Arrays.stream(p.demands()).mapToDouble(d -> -d).toArray(),
                lower, upper, senses, rhs, ptr, rows, values);
        return solver instanceof HighsHsSprSubSolver highs
                ? highs.solvePricingLp(model, deadline)
                : solver.solveLp(model, deadline);
    }
}
