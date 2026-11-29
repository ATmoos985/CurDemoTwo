package changyang.cut.apsmodule.generator.NewSolver.mip;

import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPObjective;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.OrToolsNativeLoader;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.pattern.CompactPatternSpace;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 中大规模（|P| in (2000, 50000]）的 GLOP/CLP 全空间迭代重加权 L1（IR-L1）稀疏列发现器。
 *
 * <p>单次构建紧凑 LP 并利用 GLOP 单纯形热启动在全量合法花型空间跑确定性多起点 IR-L1：
 * {@code w_p^(t) = 1 / (x_p^(t-1) + eps)} 结合精确需求耗尽奖励，
 * 从数万列中以毫秒~秒级代价筛选出 200~350 条面向“少花型组数”的核心精英列，
 * 并无条件并入当前可行基线列保底 100% 可行与零劣化。</p>
 */
public final class FullSpaceIrL1ColumnSelector {

    private static final Logger log = LoggerFactory.getLogger(FullSpaceIrL1ColumnSelector.class);

    public static final int DEFAULT_TARGET_POOL_SIZE = 240;
    private static final int DEFAULT_NUM_STARTS = 6;
    private static final int ROUNDS_PER_START = 4;
    private static final double SUPPORT_EPS = 1e-5;
    private static final double REDUCED_COST_NEIGHBOR_EPS = 1e-3;
    private static final double[] ROUND_EPSILONS = {0.8, 0.30, 0.08, 0.02};

    public record IrL1SelectionResult(
            List<PatternCandidate> pureIrL1Pool,
            List<PatternCandidate> coreSkeletonPool,
            List<PatternCandidate> selectedPool,
            String backend,
            int lpSolves,
            int activeFullColumns,
            int minLpSupportSize,
            long elapsedMs) {
    }

    private FullSpaceIrL1ColumnSelector() {
    }

    /**
     * 在完整紧凑花型空间上运行多起点 IR-L1 稀疏发现，输出精英列池（含基线保底列）。
     */
    public static IrL1SelectionResult selectEliteColumns(
            CompactPatternSpace space,
            Map<PatternCandidate, Integer> baseline,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean rollsLockedExact,
            int targetPoolSize,
            long budgetMs) {
        return selectEliteColumns(space, baseline, maxTotalOver, maxTotalRolls, maxTotalWaste,
                rollsLockedExact, targetPoolSize, DEFAULT_NUM_STARTS, 0, budgetMs);
    }

    /**
     * 在完整紧凑花型空间上运行可配置起点数与扰动盐值的多起点 IR-L1 稀疏发现。
     */
    public static IrL1SelectionResult selectEliteColumns(
            CompactPatternSpace space,
            Map<PatternCandidate, Integer> baseline,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean rollsLockedExact,
            int targetPoolSize,
            int numStarts,
            int seedSalt,
            long budgetMs) {
        return selectEliteColumns(space, baseline, maxTotalOver, maxTotalRolls, maxTotalWaste,
                rollsLockedExact, 1, targetPoolSize, numStarts, seedSalt, budgetMs);
    }

    /**
     * 在完整紧凑花型空间上运行可配置最小批量下界（支持无基线自由探索）的多起点 IR-L1 稀疏发现。
     */
    public static IrL1SelectionResult selectEliteColumns(
            CompactPatternSpace space,
            Map<PatternCandidate, Integer> baseline,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean rollsLockedExact,
            int minPatternUsage,
            int targetPoolSize,
            int numStarts,
            int seedSalt,
            long budgetMs) {
        long startedAt = System.currentTimeMillis();
        int effectiveMinUsage = Math.max(1, minPatternUsage);
        Map<PatternCandidate, Integer> safeBaseline = baseline == null ? Map.of() : baseline;
        if (space == null || space.patternCount() <= 0 || (effectiveMinUsage <= 1 && safeBaseline.isEmpty())) {
            List<PatternCandidate> baseList = new ArrayList<>(safeBaseline.keySet());
            return new IrL1SelectionResult(List.of(), baseList, baseList, "NONE", 0, 0, 0, 0L);
        }
        OrToolsNativeLoader.ensureLoaded();

        // 计算安全额外废边紧化预算
        boolean enforceWasteCap = maxTotalOver > 0 && maxTotalWaste > 0 && maxTotalWaste < Integer.MAX_VALUE;
        long extraWasteBudget = -1L;
        if (maxTotalOver == 0) {
            extraWasteBudget = Math.max(0L, space.zeroOverExtraWasteBudget(maxTotalRolls));
        } else if (rollsLockedExact && enforceWasteCap) {
            long minRealWaste = Math.max(0L, (long) space.totalWidth() - space.maxRollWidth());
            extraWasteBudget = Math.max(0L, (long) maxTotalWaste - (long) maxTotalRolls * minRealWaste);
        }

        // 筛选双向紧化后 U_p >= minPatternUsage 的活跃列索引（原始紧凑数组，零对象分配）
        int totalP = space.patternCount();
        int[] activeIdx = new int[totalP];
        int[] activeUb = new int[totalP];
        int activeCount = 0;
        for (int p = 0; p < totalP; p++) {
            int ub = space.tightUpperBound(p, maxTotalRolls, extraWasteBudget);
            if (ub > 0 && enforceWasteCap) {
                int rw = space.realWaste(p);
                if (rw > 0) {
                    long wUb = (long) maxTotalWaste / rw;
                    if (wUb < ub) {
                        ub = (int) Math.max(0L, wUb);
                    }
                }
            }
            if (ub >= effectiveMinUsage) {
                activeIdx[activeCount] = p;
                activeUb[activeCount] = ub;
                activeCount++;
            }
        }
        if (activeCount == 0) {
            List<PatternCandidate> baseList = new ArrayList<>(safeBaseline.keySet());
            return new IrL1SelectionResult(
                    List.of(), baseList, baseList, "NONE", 0, 0, 0,
                    System.currentTimeMillis() - startedAt);
        }
        activeIdx = Arrays.copyOf(activeIdx, activeCount);
        activeUb = Arrays.copyOf(activeUb, activeCount);

        // 识别 baseline 中的低车次碎花型，供第 6 组反碎花型起点定向替换
        boolean[] isSmallBaselineCol = markSmallBaselineColumns(space, activeIdx, safeBaseline);

        // 预计算各活跃列的精确需求耗尽指标 + 小需求稀缺度搭载指标（全紧凑原始数组）
        int[] exactDepletionHits = new int[activeCount];
        double[] depletionScore = new double[activeCount];
        double[] scarcityBonus = new double[activeCount];
        double avgDemand = 0.0;
        for (int w = 0; w < space.widthCount(); w++) {
            avgDemand += space.demandAt(w);
        }
        avgDemand = Math.max(1.0, avgDemand / Math.max(1, space.widthCount()));

        for (int k = 0; k < activeCount; k++) {
            int p = activeIdx[k];
            int ub = activeUb[k];
            int start = space.rowStart(p);
            int end = space.rowEnd(p);
            int hits = 0;
            double covSum = 0.0;
            double scarceSum = 0.0;
            int cnt = 0;
            for (int off = start; off < end; off++) {
                int wIdx = space.widthIndexAtOffset(off);
                int a = space.countAtOffset(off);
                int d = space.demandAt(wIdx);
                long maxProd = (long) ub * a;
                if (maxProd == d) {
                    hits++;
                }
                covSum += Math.min(1.0, (double) maxProd / Math.max(1, d));
                // 小需求宽幅越稀缺，搭载在多宽幅花型中越有价值（避免沦落为 1~2 车碎花型）
                if (d < avgDemand) {
                    scarceSum += Math.sqrt(avgDemand / Math.max(1.0, d));
                }
                cnt++;
            }
            exactDepletionHits[k] = hits;
            depletionScore[k] = 1.0 + 0.40 * hits + 0.25 * (cnt > 0 ? covSum / cnt : 0.0);
            scarcityBonus[k] = 1.0 + 0.35 * scarceSum * (cnt >= 3 ? 1.4 : 1.0);
        }

        double[] supportScores = new double[activeCount];
        double[] colScores = new double[activeCount];
        int[] lpStats = new int[] {0, Integer.MAX_VALUE};
        int safeStarts = Math.max(4, numStarts);
        String usedBackend = runMultiStartIrL1(
                "GLOP", space, activeIdx, activeUb, exactDepletionHits, depletionScore, scarcityBonus,
                isSmallBaselineCol, maxTotalOver, maxTotalRolls, maxTotalWaste,
                rollsLockedExact, safeStarts, seedSalt, supportScores, colScores, lpStats,
                startedAt + Math.max(1_000L, budgetMs));

        if (lpStats[0] == 0) {
            log.info("Full-space IR-L1 GLOP produced 0 solves; falling back to CLP");
            Arrays.fill(supportScores, 0.0);
            Arrays.fill(colScores, 0.0);
            lpStats[0] = 0;
            lpStats[1] = Integer.MAX_VALUE;
            usedBackend = runMultiStartIrL1(
                    "CLP", space, activeIdx, activeUb, exactDepletionHits, depletionScore, scarcityBonus,
                    isSmallBaselineCol, maxTotalOver, maxTotalRolls, maxTotalWaste,
                    rollsLockedExact, safeStarts, seedSalt, supportScores, colScores, lpStats,
                    startedAt + Math.max(1_500L, budgetMs));
        }

        // Pure IR-L1 自由探索池（160~230 列，不掺入旧 baseline 碎花型，彻底打破旧解盆地惯性！）
        int pureCap = Math.max(160, Math.min(230, targetPoolSize - 40));
        List<PatternCandidate> pureIrL1Pool = assembleElitePool(
                space, Map.of(), activeIdx, supportScores, pureCap);

        // Level 1 骨架+基线保底池（180~220 列）
        int skeletonCap = Math.max(safeBaseline.size() + 80, Math.min(220, Math.max(170, safeBaseline.size() + 140)));
        List<PatternCandidate> skeletonPool = assembleElitePool(
                space, safeBaseline, activeIdx, supportScores, skeletonCap);

        // Level 2 全精英互补池（240~320 列）
        int desiredCap = Math.max(skeletonPool.size() + 40,
                Math.min(340, Math.max(240, targetPoolSize)));
        List<PatternCandidate> elitePool = assembleElitePool(
                space, safeBaseline, activeIdx, colScores, desiredCap);

        long elapsed = System.currentTimeMillis() - startedAt;
        log.info("Full-space IR-L1 completed: backend={}, fullActive={}/{}, lpSolves={}, "
                        + "minLpSupport={}, purePool={}, skeletonPool={}, selectedPool={}, elapsedMs={}",
                usedBackend, activeCount, totalP, lpStats[0],
                lpStats[1] == Integer.MAX_VALUE ? -1 : lpStats[1],
                pureIrL1Pool.size(), skeletonPool.size(), elitePool.size(), elapsed);
        return new IrL1SelectionResult(
                pureIrL1Pool, skeletonPool, elitePool, usedBackend, lpStats[0], activeCount,
                lpStats[1] == Integer.MAX_VALUE ? 0 : lpStats[1], elapsed);
    }

    private static String runMultiStartIrL1(
            String backend,
            CompactPatternSpace space,
            int[] activeIdx,
            int[] activeUb,
            int[] exactDepletionHits,
            double[] depletionScore,
            double[] scarcityBonus,
            boolean[] isSmallBaselineCol,
            int maxTotalOver,
            int maxTotalRolls,
            int maxTotalWaste,
            boolean rollsLockedExact,
            int numStarts,
            int seedSalt,
            double[] supportScores,
            double[] colScores,
            int[] lpStats,
            long deadlineMs) {
        MPSolver solver = null;
        try {
            solver = MPSolver.createSolver(backend);
            if (solver == null) {
                return "NONE";
            }
            try {
                solver.setNumThreads(1);
            } catch (Exception ignored) {
            }

            int widthCount = space.widthCount();
            int activeCount = activeIdx.length;
            MPConstraint[] demandConstraints = new MPConstraint[widthCount];
            for (int w = 0; w < widthCount; w++) {
                int d = space.demandAt(w);
                demandConstraints[w] = solver.makeConstraint(d, d, "d_" + w);
            }

            MPConstraint overCapConstraint = null;
            if (maxTotalOver > 0) {
                overCapConstraint = solver.makeConstraint(0.0, maxTotalOver, "overCap");
                for (int w = 0; w < widthCount; w++) {
                    if (space.isAllowOver(w)) {
                        MPVariable ov = solver.makeNumVar(0.0, maxTotalOver, "o_" + w);
                        demandConstraints[w].setCoefficient(ov, -1.0);
                        overCapConstraint.setCoefficient(ov, 1.0);
                    }
                }
            }

            double rollsLb = rollsLockedExact ? maxTotalRolls : 0.0;
            MPConstraint rollsCap = solver.makeConstraint(rollsLb, maxTotalRolls, "rollsCap");
            MPConstraint wasteCap = (maxTotalOver > 0 && maxTotalWaste > 0 && maxTotalWaste < Integer.MAX_VALUE)
                    ? solver.makeConstraint(0.0, maxTotalWaste, "wasteCap")
                    : null;

            MPVariable[] xVars = new MPVariable[activeCount];
            for (int k = 0; k < activeCount; k++) {
                int p = activeIdx[k];
                MPVariable x = solver.makeNumVar(0.0, activeUb[k], "x_" + k);
                xVars[k] = x;
                rollsCap.setCoefficient(x, 1.0);
                if (wasteCap != null) {
                    wasteCap.setCoefficient(x, space.realWaste(p));
                }
                int start = space.rowStart(p);
                int end = space.rowEnd(p);
                for (int off = start; off < end; off++) {
                    demandConstraints[space.widthIndexAtOffset(off)]
                            .setCoefficient(x, space.countAtOffset(off));
                }
            }

            MPObjective objective = solver.objective();
            objective.setMinimization();

            double[] lastValues = new double[activeCount];
            int[] supportFreq = new int[activeCount];
            BitSet prevSupport = new BitSet(activeCount);
            BitSet currSupport = new BitSet(activeCount);

            for (int startIdx = 0; startIdx < numStarts; startIdx++) {
                if (System.currentTimeMillis() >= deadlineMs) {
                    break;
                }
                prevSupport.clear();
                for (int round = 0; round < ROUNDS_PER_START; round++) {
                    long remMs = deadlineMs - System.currentTimeMillis();
                    if (remMs < 120L) {
                        break;
                    }

                    // 更新目标权重（复用同一 LP 模型，享受单纯形热启动）
                    if (round == 0) {
                        for (int k = 0; k < activeCount; k++) {
                            double w = initialWeight(
                                    startIdx, seedSalt, space, activeIdx[k], activeUb[k],
                                    depletionScore[k], scarcityBonus[k], isSmallBaselineCol[k], supportFreq[k]);
                            objective.setCoefficient(xVars[k], w);
                        }
                    } else {
                        double eps = ROUND_EPSILONS[Math.min(round - 1, ROUND_EPSILONS.length - 1)];
                        boolean pureReweight = (startIdx % 4 == 0);
                        for (int k = 0; k < activeCount; k++) {
                            double boost = pureReweight
                                    ? 1.0
                                    : (1.0 + 0.14 * exactDepletionHits[k]) * (startIdx % 4 == 2 ? Math.sqrt(scarcityBonus[k]) : 1.0);
                            double w = 1.0 / ((lastValues[k] + eps) * boost);
                            objective.setCoefficient(xVars[k], w);
                        }
                    }

                    solver.setTimeLimit(Math.max(150L, Math.min(remMs, 1_500L)));
                    MPSolver.ResultStatus status = solver.solve();
                    if (status != MPSolver.ResultStatus.OPTIMAL) {
                        break;
                    }
                    lpStats[0]++;

                    currSupport.clear();
                    int supportSize = 0;
                    for (int k = 0; k < activeCount; k++) {
                        double val = xVars[k].solutionValue();
                        lastValues[k] = val;
                        if (val > SUPPORT_EPS) {
                            currSupport.set(k);
                            supportSize++;
                        }
                    }
                    if (supportSize > 0 && supportSize < lpStats[1]) {
                        lpStats[1] = supportSize;
                    }

                    boolean converged = round > 0 && currSupport.equals(prevSupport);
                    boolean isFinalOfStart = converged || round == ROUNDS_PER_START - 1;
                    double sparsityGain = 1.0 / Math.max(1, supportSize);
                    // 若刷新或追平当前最稀疏 LP 顶点，给整套支撑骨架强加分，保证完整进入 Level 1 纯金骨架池
                    double recordBonus = (supportSize <= lpStats[1] + 1 && isFinalOfStart) ? 4.5 : 1.0;
                    double roundBoost = (isFinalOfStart ? 3.5 : (1.0 + 0.3 * round)) * recordBonus;

                    for (int k = currSupport.nextSetBit(0); k >= 0; k = currSupport.nextSetBit(k + 1)) {
                        double val = lastValues[k];
                        double fracDist = Math.abs(val - Math.rint(val));
                        double nearIntBonus = fracDist < 0.08 ? 1.35 : 1.0;
                        double delta = sparsityGain * roundBoost * nearIntBonus * (1.0 + Math.log1p(val));
                        supportScores[k] += delta;
                        colScores[k] += delta * 4.0;
                        if (isFinalOfStart) {
                            supportFreq[k]++;
                        }
                    }

                    // 在每个起点最终轮，仅吸收 reduced cost 极紧（<= 5e-4）的替代列进入 Level 2 互补池
                    if (isFinalOfStart) {
                        for (int k = 0; k < activeCount; k++) {
                            if (currSupport.get(k)) {
                                continue;
                            }
                            double rc = xVars[k].reducedCost();
                            if (Double.isFinite(rc) && rc >= -1e-6 && rc <= REDUCED_COST_NEIGHBOR_EPS) {
                                colScores[k] += 0.12 * sparsityGain * depletionScore[k];
                            }
                        }
                    }

                    if (converged) {
                        break;
                    }
                    prevSupport.clear();
                    prevSupport.or(currSupport);
                }
            }
            return backend;
        } catch (Exception e) {
            log.warn("Full-space IR-L1 failed on backend={}: {}", backend, e.getMessage());
            return backend;
        } finally {
            if (solver != null) {
                solver.delete();
            }
        }
    }

    private static double initialWeight(
            int startIdx,
            int seedSalt,
            CompactPatternSpace space,
            int p,
            int ub,
            double depletionScore,
            double scarcityBonus,
            boolean isSmallBaseline,
            int supportFreq) {
        int extraWaste = space.extraWaste(p);
        int distinct = space.distinctCount(p);
        double antiFrag = isSmallBaseline ? (seedSalt > 0 ? 2.6 : 1.85) : 1.0;
        if (seedSalt == 0) {
            return switch (startIdx) {
                // 正交系列 1：多宽幅 + 小需求稀缺搭载（让小需求搭大需求顺风车，专治 37+ 宽幅碎花型）
                case 0 -> 1.0 / (Math.pow(distinct, 1.35) * scarcityBonus * depletionScore);
                // 正交系列 2：无偏均匀启动（经典 Candes-Wakin-Boyd 纯 l0 代理）
                case 1 -> 1.0 + 1e-4 * extraWaste;
                // 正交系列 3：精确需求耗尽 + 中性宽幅混合
                case 2 -> 1.0 / (Math.pow(ub + 1.0, 0.55) * depletionScore * Math.pow(distinct, 0.6));
                // 正交系列 4：纯多宽幅拼车优先（强压单宽幅贪心列）
                case 3 -> 1.0 / (Math.pow(distinct + 0.25, 1.6) * Math.sqrt(ub + 1.0));
                // 正交系列 5：低废边 + 稀缺搭载
                case 4 -> (1.0 + 0.002 * extraWaste) / (scarcityBonus * Math.sqrt(ub + 1.0));
                // 正交系列 6：温和 Tabu 互补骨架探索（避开已频繁入选支撑列，补充整数化替代列）
                case 5 -> ((1.0 + 0.85 * supportFreq) * (0.76 + 0.48 * deterministicHash01(p, 5)))
                        / (Math.pow(distinct, 1.1) * scarcityBonus * depletionScore);
                // 正交系列 7：反碎花型定向启动
                case 6 -> (antiFrag / (Math.pow(distinct, 1.1) * scarcityBonus));
                default -> {
                    // 温和 Tabu 多样性探索：轮换不同正交基（多宽幅稀缺 vs 无偏 vs 耗尽），发现互补稀疏骨架
                    double tabu = 1.0 + 0.85 * supportFreq;
                    double jitter = 0.72 + 0.56 * deterministicHash01(p, startIdx);
                    double base = switch (startIdx % 3) {
                        case 0 -> 1.0 / (Math.pow(distinct, 1.3) * scarcityBonus);
                        case 1 -> 1.0 / (Math.sqrt(ub + 1.0) * depletionScore);
                        default -> 1.0 / (Math.pow(distinct + 0.4, 1.1) * Math.pow(ub + 1.0, 0.45) * depletionScore);
                    };
                    yield base * tabu * jitter * (startIdx % 4 == 0 ? antiFrag : 1.0);
                }
            };
        }
        // Pass 2 定向反碎花型 + 多宽幅稀缺搭载探索
        double tabu = 1.0 + 1.15 * supportFreq;
        double jitter = 0.68 + 0.64 * deterministicHash01(p, startIdx + seedSalt * 31);
        double base = (startIdx % 2 == 0)
                ? (1.0 / (Math.pow(distinct, 1.3) * scarcityBonus * depletionScore))
                : (1.0 / (Math.pow(ub + 1.0, 0.6) * depletionScore));
        return base * tabu * jitter * antiFrag;
    }

    private static double deterministicHash01(int p, int salt) {
        long x = ((long) p + 1L) * 0x9E3779B97F4A7C15L ^ ((long) salt * 0x517CC1B727220A95L);
        x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
        x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
        x = x ^ (x >>> 31);
        return ((x >>> 11) & 0x1FFFFFL) / (double) (1L << 21);
    }

    private static boolean[] markSmallBaselineColumns(
            CompactPatternSpace space,
            int[] activeIdx,
            Map<PatternCandidate, Integer> baseline) {
        boolean[] mark = new boolean[activeIdx.length];
        if (baseline.isEmpty()) {
            return mark;
        }
        int[] usages = baseline.values().stream().mapToInt(Integer::intValue).sorted().toArray();
        int smallThreshold = Math.max(4, usages[usages.length / 2]);
        Set<String> smallSigs = new HashSet<>();
        for (Map.Entry<PatternCandidate, Integer> entry : baseline.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0 && entry.getValue() <= smallThreshold) {
                smallSigs.add(entry.getKey().signature());
            }
        }
        if (smallSigs.isEmpty()) {
            return mark;
        }
        for (int k = 0; k < activeIdx.length; k++) {
            int p = activeIdx[k];
            if (smallSigs.contains(signatureOf(space, p))) {
                mark[k] = true;
            }
        }
        return mark;
    }

    private static String signatureOf(CompactPatternSpace space, int p) {
        StringBuilder sb = new StringBuilder(32);
        sb.append(space.rollWidth(p)).append('|');
        int start = space.rowStart(p);
        int end = space.rowEnd(p);
        for (int off = start; off < end; off++) {
            if (off > start) {
                sb.append(',');
            }
            sb.append(space.widthAt(space.widthIndexAtOffset(off)))
                    .append('x')
                    .append(space.countAtOffset(off));
        }
        return sb.toString();
    }

    private static List<PatternCandidate> assembleElitePool(
            CompactPatternSpace space,
            Map<PatternCandidate, Integer> baseline,
            int[] activeIdx,
            double[] colScores,
            int targetPoolSize) {
        Map<String, PatternCandidate> selected = new LinkedHashMap<>(targetPoolSize * 2);
        // 1. 无条件保留全部基线列（保证 100% 可行与热启动有效）
        for (PatternCandidate base : baseline.keySet()) {
            selected.putIfAbsent(base.signature(), base);
        }

        // 2. 对所有正得分列按得分降序、原始索引升序（100% 确定性）排序
        int activeCount = activeIdx.length;
        int scoredCount = 0;
        for (int k = 0; k < activeCount; k++) {
            if (colScores[k] > 0.0) {
                scoredCount++;
            }
        }
        Integer[] order = new Integer[scoredCount];
        int pos = 0;
        for (int k = 0; k < activeCount; k++) {
            if (colScores[k] > 0.0) {
                order[pos++] = k;
            }
        }
        Arrays.sort(order, (a, b) -> {
            int cmp = Double.compare(colScores[b], colScores[a]);
            if (cmp != 0) {
                return cmp;
            }
            return Integer.compare(activeIdx[a], activeIdx[b]);
        });

        // 3. 优先按高分吸纳 IR-L1 发现的稀疏核心列（前 80% 名额纯按分值，剩余名额保底每宽幅覆盖）
        int pureScoreCap = Math.min(targetPoolSize,
                selected.size() + Math.max(120, (targetPoolSize - selected.size()) * 80 / 100));
        int[] widthCoverage = new int[space.widthCount()];
        for (int k : order) {
            if (selected.size() >= pureScoreCap) {
                break;
            }
            int p = activeIdx[k];
            PatternCandidate pc = space.toPatternCandidate(p);
            if (selected.putIfAbsent(pc.signature(), pc) == null) {
                incrementCoverage(space, p, widthCoverage);
            }
        }

        // 4. 宽幅覆盖保底：给覆盖偏薄的宽幅补足高分列，防止局部需求因缺列无法合并
        int perWidthMin = Math.max(3, Math.min(8, targetPoolSize / Math.max(1, space.widthCount())));
        for (int k : order) {
            if (selected.size() >= targetPoolSize) {
                break;
            }
            int p = activeIdx[k];
            if (!helpsUnderCoveredWidth(space, p, widthCoverage, perWidthMin)) {
                continue;
            }
            PatternCandidate pc = space.toPatternCandidate(p);
            if (selected.putIfAbsent(pc.signature(), pc) == null) {
                incrementCoverage(space, p, widthCoverage);
            }
        }

        // 5. 若仍有余额，继续按分值补满
        for (int k : order) {
            if (selected.size() >= targetPoolSize) {
                break;
            }
            int p = activeIdx[k];
            PatternCandidate pc = space.toPatternCandidate(p);
            selected.putIfAbsent(pc.signature(), pc);
        }

        return new ArrayList<>(selected.values());
    }

    private static void incrementCoverage(CompactPatternSpace space, int p, int[] widthCoverage) {
        int start = space.rowStart(p);
        int end = space.rowEnd(p);
        for (int off = start; off < end; off++) {
            widthCoverage[space.widthIndexAtOffset(off)]++;
        }
    }

    private static boolean helpsUnderCoveredWidth(
            CompactPatternSpace space, int p, int[] widthCoverage, int perWidthMin) {
        int start = space.rowStart(p);
        int end = space.rowEnd(p);
        for (int off = start; off < end; off++) {
            if (widthCoverage[space.widthIndexAtOffset(off)] < perWidthMin) {
                return true;
            }
        }
        return false;
    }
}
