package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.ComputationCancellation;
import com.example.cutdemotwo.algorithm.api.ComputationTimeout;
import com.example.cutdemotwo.algorithm.api.SlittingRangeProbe;
import com.example.cutdemotwo.contracts.slitting.RangeProbeResult;
import com.example.cutdemotwo.contracts.slitting.RangeProbeResult.Recommendation;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingValidation;
import com.example.cutdemotwo.algorithm.slitting.HighsPatternEnumerator.EnumeratedPatterns;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Read-only grouped L1 relaxation. Timeouts and truncated spaces never certify a boundary. */
public final class SlittingWidthRangeProber implements SlittingRangeProbe, AutoCloseable {
    private static final long BUDGET_NS = TimeUnit.MILLISECONDS.toNanos(1450);
    private static final RangeProbeResult UNKNOWN = new RangeProbeResult(null, null, List.of(), List.of(), false);
    private final HighsProcessBridge highs = HighsProcessBridge.forRangeProbe();
    private final long budgetNs;
    // Native library loading, backend detection and process cleanup may block outside the LP
    // time limit. Bound caller latency and work in flight even during simultaneous cold starts.
    // corePoolSize=2 + allowCoreThreadTimeOut(true) ensures 2-way parallelism even with ArrayBlockingQueue.
    private final ThreadPoolExecutor workers = createWorkers();

    public SlittingWidthRangeProber() {
        this(BUDGET_NS);
    }

    SlittingWidthRangeProber(long budgetNs) {
        this.budgetNs = Math.max(1L, budgetNs);
    }

    private static ThreadPoolExecutor createWorkers() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                2,
                2,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(8),
                task -> {
                    Thread thread = new Thread(task, "slitting-range-probe");
                    thread.setDaemon(true);
                    return thread;
                }
        );
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    ThreadPoolExecutor workersForTest() {
        return workers;
    }

    /** Called once at service startup, outside the interactive request budget. */
    public void warmUp() {
        try {
            if (highs.isInProcessLpEnabled()
                    && highs.effectiveBackendMode() == HighsProcessBridge.BackendMode.AUTO
                    && HighsInProcessSolver.isAvailable()) {
                return;
            }
            if (highs.detectBackend() != HighsProcessBridge.Backend.SCIPY_HIGHS) return;
            var model = new HsSprSubSolver.LpModel(1, 1, new double[]{1}, new double[]{0},
                    new double[]{1}, new HsSprSubSolver.RowSense[]{HsSprSubSolver.RowSense.EQ},
                    new double[]{1}, new int[]{0, 1}, new int[]{0}, new double[]{1});
            new HighsHsSprSubSolver(highs).solveLp(model, System.nanoTime() + TimeUnit.SECONDS.toNanos(12));
        } catch (RuntimeException unavailable) {
            org.slf4j.LoggerFactory.getLogger(SlittingWidthRangeProber.class)
                    .warn("Range-probe backend warmup did not complete", unavailable);
        }
    }

    @Override
    public RangeProbeResult probe(SlittingProblem p, Integer floorMinWidthMm) {
        long deadline = System.nanoTime() + budgetNs;
        SlittingValidation.validateProblem(p);
        if (p.maxKnives() != null || p.minBladeSpacingMm() != null || p.hasForbiddenNarrowEdge()
                || p.effectiveKerfMm() > 0 || p.hasCandidateRollWidths()) {
            throw new SlittingValidation.ValidationException("UNSUPPORTED", "带刀架物理约束或候选母卷池的工单暂不支持幅宽探测");
        }
        int step = p.widthStepMm(), min = p.minWidthMm();
        int maxOrder = p.orders().stream().mapToInt(SlittingProblem.Order::widthMm).max().orElseThrow();
        int floor = floorMinWidthMm == null ? Math.min(min, Math.max(maxOrder, min - 500)) : floorMinWidthMm;
        if (floor <= 0 || floor > min || (floorMinWidthMm != null && (min - floor) % step != 0)) {
            throw new SlittingValidation.ValidationException("INVALID_INPUT", "探测底线须为正数，低于或等于主力下界并与步长对齐");
        }
        // Every recommended minimum must also pass the solve request's 1001-width limit.
        long lowestApplicable = min - (1000L - (p.maxWidthMm() - min) / step) * step;
        if (floorMinWidthMm != null && floor < lowestApplicable) {
            throw new SlittingValidation.ValidationException("INVALID_INPUT", "探测底线超出可回填的 1001 个宽度档位");
        }
        floor = (int) Math.max(floor, lowestApplicable);
        int alignedFloor = min - ((min - floor) / step) * step;
        var snapshot = new AtomicReference<>(UNKNOWN);
        Future<RangeProbeResult> job;
        try {
            job = workers.submit(() -> {
                if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) {
                    return UNKNOWN;
                }
                if (SlittingProblem.ENGINE_HIGHS.equals(p.engine())) {
                    return new Search(p, alignedFloor, new HighsHsSprSubSolver(highs), deadline, snapshot).run();
                }
                try (var solver = new OrToolsHsSprSubSolver()) {
                    return new Search(p, alignedFloor, solver, deadline, snapshot).run();
                }
            });
        } catch (RejectedExecutionException busy) {
            return UNKNOWN;
        }
        try {
            return job.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException timeout) {
            job.cancel(true);
            return snapshot.get();
        } catch (InterruptedException interrupted) {
            job.cancel(true);
            Thread.currentThread().interrupt();
            throw new CancellationException("幅宽探测已取消");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof ComputationTimeout) return snapshot.get();
            if (failed.getCause() instanceof RuntimeException cause) throw cause;
            throw new IllegalStateException("幅宽探测未完成", failed.getCause());
        }
    }

    @Override
    public void close() {
        workers.shutdownNow();
        highs.close();
    }

    static List<Integer> bottlenecks(EnumeratedPatterns main, HsSprSubSolver solver, long deadline) {
        return SlittingProbeLp.bottlenecks(main, solver, deadline);
    }

    private record GroupKey(long length, String surface) {}
    private record Group(int[] widths, int[] demands, long length, double demandedArea) {}
    private record Evaluation(Boolean feasible, Recommendation recommendation) {}

    private static List<Group> groups(SlittingProblem p) {
        Map<GroupKey, TreeMap<Integer, Integer>> grouped = new LinkedHashMap<>();
        for (var order : p.orders()) {
            grouped.computeIfAbsent(new GroupKey(order.lengthMm(), order.surfaceTreatment()),
                    ignored -> new TreeMap<>()).merge(order.widthMm(), order.quantity(), Math::addExact);
        }
        List<Group> result = new ArrayList<>();
        grouped.forEach((key, demand) -> {
            double area = demand.entrySet().stream().mapToDouble(e ->
                    (double) e.getKey() * e.getValue() * key.length()).sum();
            result.add(new Group(demand.keySet().stream().mapToInt(i -> i).toArray(),
                    demand.values().stream().mapToInt(i -> i).toArray(), key.length(), area));
        });
        return result;
    }

    private static final class Search {
        final SlittingProblem problem;
        final int floor, step;
        final HsSprSubSolver solver;
        final long deadline;
        final Map<Integer, Evaluation> evaluated = new TreeMap<>(Comparator.reverseOrder());
        final List<Group> groups;
        final AtomicReference<RangeProbeResult> snapshot;
        final List<Integer> bottlenecks = new ArrayList<>();
        Integer boundary;

        Search(SlittingProblem p, int floor, HsSprSubSolver solver, long deadline,
                AtomicReference<RangeProbeResult> snapshot) {
            this.problem = p;
            this.step = p.widthStepMm();
            this.floor = floor;
            this.solver = solver;
            this.deadline = deadline;
            this.groups = groups(p);
            this.snapshot = snapshot;
        }

        RangeProbeResult run() {
            int min = problem.minWidthMm();
            var current = evaluate(min);
            if (current == null) return publish(false);
            if (current) boundary = min;
            if (floor == min) return publish(true);
            if (current) {
                // Width conservation gives a floor independent of the band. If every
                // group attains it, wider bands can add no non-dominated recommendation.
                int physicalLowerBound = groups.stream().mapToInt(g -> (int) Math.ceil(
                        g.demandedArea() / ((double) g.length() * problem.maxWidthMm()) - 1e-8)).sum();
                if (evaluated.get(min).recommendation().rollsLowerBound() == physicalLowerBound) return publish(true);
            }
            var low = evaluate(floor);
            if (low == null) return publish(false);
            if (!low) return publish(true);
            if (!current) {
                int lo = 0, hi = (min - floor) / step;
                int stride = Math.max(1, 50 / step);
                while (hi - lo > stride) {
                    int mid = lo + Math.max(1, ((hi - lo) / 2) / stride) * stride;
                    var feasible = evaluate(floor + mid * step);
                    if (feasible == null) return publish(false);
                    if (feasible) lo = mid;
                    else hi = mid;
                }
                while (hi - lo > 1) {
                    int mid = lo + (hi - lo) / 2;
                    var feasible = evaluate(floor + mid * step);
                    if (feasible == null) return publish(false);
                    if (feasible) lo = mid;
                    else hi = mid;
                }
                boundary = floor + lo * step;
            }
            publish(false);
            int balanced = floor + ((boundary - floor) / step / 2) * step;
            return publish(evaluate(balanced) != null);
        }

        Boolean evaluate(int lower) {
            if (evaluated.containsKey(lower)) return evaluated.get(lower).feasible();
            int patterns = 0, rolls = 0;
            double used = 0, available = 0;
            List<Integer> evidence = new ArrayList<>();
            for (var g : groups) {
                ComputationCancellation.check();
                if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) return null;
                // The legacy enumerator recurses one frame per strip. Extremely fine
                // gauges need a separate non-recursive column generator.
                if (problem.maxWidthMm() / g.widths()[0] > 1024
                        && Arrays.stream(g.demands()).sum() > 1024) return null;
                var pool = HighsPatternEnumerator.enumerate(g.widths(), g.demands(), lower,
                        problem.maxWidthMm(), step,
                        problem.maxDistinctWidths() == null ? 6 : problem.maxDistinctWidths(),
                        0, false, HighsPatternEnumerator.DEFAULT_MAX_PATTERNS, deadline);
                if (pool.timedOut() || pool.truncated()) return null;
                var lp = SlittingProbeLp.evaluate(pool, solver, deadline, lower == problem.minWidthMm());
                if (lp.feasible() == null) return null;
                evidence.addAll(lp.bottlenecks());
                if (!lp.feasible()) {
                    if (lower == problem.minWidthMm()) collect(lp.bottlenecks());
                    evaluated.put(lower, new Evaluation(false, null));
                    publish(false);
                    return false;
                }
                int groupRolls = (int) Math.ceil(lp.rolls() - 1e-7);
                rolls += groupRolls;
                patterns += pool.patternCount();
                used += g.demandedArea();
                available += (double) groupRolls * g.length() * problem.motherWidthMm();
            }
            if (lower == problem.minWidthMm()) collect(evidence);
            var rec = new Recommendation(lower, rolls, 100.0 * used / available, true, patterns);
            evaluated.put(lower, new Evaluation(true, rec));
            publish(false);
            return true;
        }

        void collect(List<Integer> widths) {
            for (int width : widths) {
                if (bottlenecks.size() < 3 && !bottlenecks.contains(width)) bottlenecks.add(width);
            }
        }

        RangeProbeResult publish(boolean complete) {
            List<Recommendation> frontier = new ArrayList<>();
            for (var entry : evaluated.values()) {
                var candidate = entry.recommendation();
                if (candidate == null) continue;
                boolean dominated = frontier.stream().anyMatch(tighter ->
                        tighter.rollsLowerBound() <= candidate.rollsLowerBound()
                        && tighter.estimatedUtilizationPct() >= candidate.estimatedUtilizationPct() - 1e-8);
                if (!dominated) frontier.add(candidate);
            }
            if (frontier.size() > 3) {
                frontier = List.of(frontier.get(0), frontier.get(frontier.size() / 2), frontier.get(frontier.size() - 1));
            }
            var current = evaluated.get(problem.minWidthMm());
            var result = new RangeProbeResult(current == null ? null : current.feasible(), boundary,
                    frontier, bottlenecks, complete);
            snapshot.set(result);
            return result;
        }
    }
}
