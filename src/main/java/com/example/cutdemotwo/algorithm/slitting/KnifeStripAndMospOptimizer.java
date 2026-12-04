package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;

import java.util.*;

/**
 * 一维分切“刀型内条序重排（Viterbi 精确 DP）+ 车次排序 + 开放栈最小化（MOSP）”联合优化器。
 * 借鉴 Guimarães, Poldi &amp; Martin (2025–2026) CS-LOSP 联合建模思想：
 * 在不改变任何车次工位规格与订单履约的前提下，协同优化物理切条排列 {@code stripOrderMm}
 * 与车次执行顺序，同步压降相邻换刀/移刀次数与峰值同时开放订单栈数（MOSP）。
 */
public final class KnifeStripAndMospOptimizer {
    private static final int MAX_STRIP_CANDIDATES = 48;
    private static final int MAX_STARTS = 16;

    private KnifeStripAndMospOptimizer() {}

    public record OpenStackMetrics(int maxOpenStacks, int totalOpenStackSpan) {}

    private record ViterbiResult(int knifeChanges, int[] chosenCandidates) {}

    private record SeqScore(int openStackViolation, int knifeChanges, int maxOpenStacks, int totalSpan)
            implements Comparable<SeqScore> {
        @Override
        public int compareTo(SeqScore o) {
            int c = Integer.compare(this.openStackViolation, o.openStackViolation);
            if (c != 0) return c;
            c = Integer.compare(this.knifeChanges, o.knifeChanges);
            if (c != 0) return c;
            c = Integer.compare(this.maxOpenStacks, o.maxOpenStacks);
            if (c != 0) return c;
            return Integer.compare(this.totalSpan, o.totalSpan);
        }
    }

    public static Set<Integer> knifePositionsForStripOrder(List<Integer> stripOrderMm, int leftTrimMm, int kerfMm) {
        if (stripOrderMm == null || stripOrderMm.isEmpty()) return Set.of();
        int safeLeftTrim = Math.max(0, leftTrimMm);
        int safeKerf = Math.max(0, kerfMm);
        Set<Integer> positions = new LinkedHashSet<>();
        int cursor = safeLeftTrim;
        if (safeLeftTrim > 0) positions.add(safeLeftTrim);
        int total = stripOrderMm.size();
        for (int i = 0; i < total; i++) {
            cursor += stripOrderMm.get(i);
            positions.add(cursor);
            if (i + 1 < total) cursor += safeKerf;
        }
        return Collections.unmodifiableSet(positions);
    }

    public static OpenStackMetrics evaluateOpenStacks(List<SlittingResult.Pattern> patterns, int[] order) {
        if (patterns == null || patterns.isEmpty() || order == null || order.length == 0) {
            return new OpenStackMetrics(0, 0);
        }
        int n = order.length;
        Map<String, Integer> firstPos = new HashMap<>();
        Map<String, Integer> lastPos = new HashMap<>();
        for (int t = 0; t < n; t++) {
            SlittingResult.Pattern pat = patterns.get(order[t]);
            Set<String> keys = extractStackKeys(pat);
            for (String key : keys) {
                firstPos.putIfAbsent(key, t);
                lastPos.put(key, t);
            }
        }
        if (firstPos.isEmpty()) return new OpenStackMetrics(0, 0);

        int[] diff = new int[n + 1];
        int totalSpan = 0;
        for (Map.Entry<String, Integer> entry : firstPos.entrySet()) {
            int f = entry.getValue();
            int l = lastPos.get(entry.getKey());
            diff[f]++;
            diff[l + 1]--;
            totalSpan += (l - f + 1);
        }
        int cur = 0;
        int maxOpen = 0;
        for (int t = 0; t < n; t++) {
            cur += diff[t];
            if (cur > maxOpen) maxOpen = cur;
        }
        return new OpenStackMetrics(maxOpen, totalSpan);
    }

    public static KnifeSetupSequenceOptimizer.OptimizationOutcome optimizeJoint(
            List<SlittingResult.Pattern> patterns,
            int leftTrimMm,
            int kerfMm,
            Integer maxOpenStacksLimit
    ) {
        if (patterns == null || patterns.isEmpty()) {
            var summary = new SlittingResult.KnifeSequenceSummary(
                    SlittingProblem.KNIFE_SEQ_JOINT_STRIP_MOSP, 0, 0, 0, 0, 0, 0,
                    maxOpenStacksLimit, true, 0);
            return new KnifeSetupSequenceOptimizer.OptimizationOutcome(List.of(), 0, 0, 0, summary);
        }
        int n = patterns.size();
        int[] originalOrder = new int[n];
        for (int i = 0; i < n; i++) originalOrder[i] = i;

        // Baseline: original pattern order with canonical ascending strip order
        List<Set<Integer>> canonicalKnives = new ArrayList<>(n);
        for (SlittingResult.Pattern p : patterns) {
            canonicalKnives.add(KnifeSetupSequenceOptimizer.knifePositions(p, leftTrimMm, kerfMm));
        }
        int originalKnifeChanges = 0;
        for (int i = 0; i + 1 < n; i++) {
            originalKnifeChanges += KnifeSetupSequenceOptimizer.transitionCost(
                    canonicalKnives.get(i), canonicalKnives.get(i + 1));
        }
        OpenStackMetrics baselineStacks = evaluateOpenStacks(patterns, originalOrder);

        if (n == 1) {
            List<Integer> asc = canonicalAscendingStrips(patterns.get(0));
            SlittingResult.Pattern p0 = patterns.get(0).withStripOrderMm(asc);
            boolean sat = maxOpenStacksLimit == null || baselineStacks.maxOpenStacks() <= maxOpenStacksLimit;
            var summary = new SlittingResult.KnifeSequenceSummary(
                    SlittingProblem.KNIFE_SEQ_JOINT_STRIP_MOSP, 0, 0, 0, 0,
                    baselineStacks.maxOpenStacks(), baselineStacks.maxOpenStacks(),
                    maxOpenStacksLimit, sat, baselineStacks.totalOpenStackSpan());
            return new KnifeSetupSequenceOptimizer.OptimizationOutcome(List.of(p0), 0, 0, 0, summary);
        }

        // Collect union of canonical knife coordinates across all patterns to guide boundary-aligned permutations
        Set<Integer> globalKnifeTargets = new LinkedHashSet<>();
        for (Set<Integer> ks : canonicalKnives) globalKnifeTargets.addAll(ks);

        // Build candidate strip permutations (index 0 is always canonical ascending)
        List<List<List<Integer>>> candStrips = new ArrayList<>(n);
        List<List<Set<Integer>>> candKnives = new ArrayList<>(n);
        List<Set<String>> stackKeys = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            List<List<Integer>> cands = buildStripCandidates(patterns.get(i), globalKnifeTargets, leftTrimMm, kerfMm);
            candStrips.add(cands);
            List<Set<Integer>> kList = new ArrayList<>(cands.size());
            for (List<Integer> stripOrder : cands) {
                kList.add(knifePositionsForStripOrder(stripOrder, leftTrimMm, kerfMm));
            }
            candKnives.add(kList);
            stackKeys.add(extractStackKeys(patterns.get(i)));
        }

        // Precompute optimistic pairwise transition lower bound minDist[i][j]
        int[][] minDist = new int[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                int bestPair = Integer.MAX_VALUE;
                for (Set<Integer> ka : candKnives.get(i)) {
                    for (Set<Integer> kb : candKnives.get(j)) {
                        int c = KnifeSetupSequenceOptimizer.transitionCost(ka, kb);
                        if (c < bestPair) bestPair = c;
                        if (bestPair == 0) break;
                    }
                    if (bestPair == 0) break;
                }
                minDist[i][j] = minDist[j][i] = (bestPair == Integer.MAX_VALUE ? 0 : bestPair);
            }
        }

        // Evaluate original order with Viterbi strip alignment as initial incumbent
        int[] bestOrder = originalOrder.clone();
        ViterbiResult bestViterbi = solveViterbi(candKnives, bestOrder);
        OpenStackMetrics bestStacks = baselineStacks;
        SeqScore bestScore = scoreOf(bestViterbi.knifeChanges(), bestStacks, maxOpenStacksLimit);

        // Build diverse candidate sequences
        List<int[]> seeds = new ArrayList<>();
        seeds.add(originalOrder.clone());
        // Legacy TSP order
        var legacy = KnifeSetupSequenceOptimizer.optimize(patterns, leftTrimMm, kerfMm);
        seeds.add(mapOrderByReference(patterns, legacy.orderedPatterns()));

        // Multi-start Nearest Neighbor on optimistic minDist
        int step = Math.max(1, n / MAX_STARTS);
        for (int s = 0; s < n && seeds.size() < MAX_STARTS + 2; s += step) {
            seeds.add(nearestNeighbor(s, minDist));
        }
        // Multi-start MOSP-aware greedy sequencing (minimizes new open stacks, breaks ties by minDist)
        for (int s = 0; s < n && seeds.size() < MAX_STARTS * 2 + 2; s += step) {
            seeds.add(mospGreedyOrder(s, stackKeys, minDist));
        }

        // Evaluate & locally refine candidate sequences
        for (int[] seed : seeds) {
            int[] refined = refineOrderFast(seed, patterns, minDist, maxOpenStacksLimit);
            ViterbiResult vr = solveViterbi(candKnives, refined);
            OpenStackMetrics st = evaluateOpenStacks(patterns, refined);
            SeqScore sc = scoreOf(vr.knifeChanges(), st, maxOpenStacksLimit);
            if (sc.compareTo(bestScore) < 0) {
                bestScore = sc;
                bestOrder = refined;
                bestViterbi = vr;
                bestStacks = st;
            }
        }

        // Final exact-Viterbi 2-Opt & swap polish on global best order (bounded for large n)
        if (n <= 40) {
            boolean improved = true;
            int passes = 0;
            while (improved && passes < 4) {
                improved = false;
                passes++;
                for (int i = 0; i < n - 1; i++) {
                    for (int j = i + 1; j < n; j++) {
                        int[] cand = bestOrder.clone();
                        reverseSegment(cand, i, j);
                        OpenStackMetrics st = evaluateOpenStacks(patterns, cand);
                        int viol = violationOf(st.maxOpenStacks(), maxOpenStacksLimit);
                        if (viol > bestScore.openStackViolation()) continue;
                        ViterbiResult vr = solveViterbi(candKnives, cand);
                        SeqScore sc = scoreOf(vr.knifeChanges(), st, maxOpenStacksLimit);
                        if (sc.compareTo(bestScore) < 0) {
                            bestScore = sc;
                            bestOrder = cand;
                            bestViterbi = vr;
                            bestStacks = st;
                            improved = true;
                        }
                    }
                }
            }
        }

        List<SlittingResult.Pattern> orderedPatterns = new ArrayList<>(n);
        int stripReorderedCount = 0;
        for (int t = 0; t < n; t++) {
            int pIdx = bestOrder[t];
            int candIdx = bestViterbi.chosenCandidates()[t];
            List<Integer> chosenOrder = candStrips.get(pIdx).get(candIdx);
            if (candIdx != 0) stripReorderedCount++;
            orderedPatterns.add(patterns.get(pIdx).withStripOrderMm(chosenOrder));
        }

        int saved = Math.max(0, originalKnifeChanges - bestViterbi.knifeChanges());
        boolean limitSat = maxOpenStacksLimit == null || bestStacks.maxOpenStacks() <= maxOpenStacksLimit;
        var summary = new SlittingResult.KnifeSequenceSummary(
                SlittingProblem.KNIFE_SEQ_JOINT_STRIP_MOSP,
                originalKnifeChanges,
                bestViterbi.knifeChanges(),
                saved,
                stripReorderedCount,
                bestStacks.maxOpenStacks(),
                baselineStacks.maxOpenStacks(),
                maxOpenStacksLimit,
                limitSat,
                bestStacks.totalOpenStackSpan()
        );
        return new KnifeSetupSequenceOptimizer.OptimizationOutcome(
                orderedPatterns, originalKnifeChanges, bestViterbi.knifeChanges(), saved, summary);
    }

    private static Set<String> extractStackKeys(SlittingResult.Pattern pat) {
        Set<String> keys = new LinkedHashSet<>();
        if (pat.allocations() != null && !pat.allocations().isEmpty()) {
            for (SlittingResult.Allocation a : pat.allocations()) {
                if (a.orderId() != null && !a.orderId().isBlank()) keys.add(a.orderId());
            }
        }
        if (keys.isEmpty() && pat.stations() != null) {
            for (SlittingResult.Station s : pat.stations()) {
                keys.add("W:" + s.widthMm());
            }
        }
        return keys;
    }

    private static List<Integer> canonicalAscendingStrips(SlittingResult.Pattern pat) {
        List<Integer> strips = new ArrayList<>();
        List<SlittingResult.Station> sorted = new ArrayList<>(pat.stations());
        sorted.sort(Comparator.comparingInt(SlittingResult.Station::widthMm));
        for (SlittingResult.Station st : sorted) {
            for (int c = 0; c < st.countPerRepetition(); c++) strips.add(st.widthMm());
        }
        return List.copyOf(strips);
    }

    private static List<List<Integer>> buildStripCandidates(
            SlittingResult.Pattern pat,
            Set<Integer> globalTargets,
            int leftTrimMm,
            int kerfMm
    ) {
        List<Integer> asc = canonicalAscendingStrips(pat);
        if (asc.size() <= 1 || new HashSet<>(asc).size() <= 1) {
            return List.of(asc);
        }

        LinkedHashSet<List<Integer>> unique = new LinkedHashSet<>();
        unique.add(asc);

        // Descending
        List<Integer> desc = new ArrayList<>(asc);
        Collections.reverse(desc);
        unique.add(List.copyOf(desc));

        // Alternating low-high & high-low
        unique.add(alternatingOrder(asc, true));
        unique.add(alternatingOrder(asc, false));

        // If small distinct permutation count, enumerate up to MAX_STRIP_CANDIDATES exact multiset permutations
        if (asc.size() <= 6) {
            enumeratePermutations(asc, unique, MAX_STRIP_CANDIDATES);
        } else {
            // Cyclic shifts & distinct-width lead orders
            for (int shift = 1; shift < asc.size() && unique.size() < 24; shift++) {
                List<Integer> rot = new ArrayList<>(asc.size());
                for (int i = 0; i < asc.size(); i++) rot.add(asc.get((i + shift) % asc.size()));
                unique.add(List.copyOf(rot));
            }
            // Boundary-aligned greedy permutations targeting shared global knife coordinates
            List<Integer> alignedFwd = greedyAlignedPermutation(asc, globalTargets, leftTrimMm, kerfMm, true);
            unique.add(alignedFwd);
            List<Integer> alignedRev = new ArrayList<>(alignedFwd);
            Collections.reverse(alignedRev);
            unique.add(List.copyOf(alignedRev));
            unique.add(greedyAlignedPermutation(asc, globalTargets, leftTrimMm, kerfMm, false));
            // Single-adjacent-pair swaps on asc and desc
            for (int i = 0; i + 1 < asc.size() && unique.size() < MAX_STRIP_CANDIDATES; i++) {
                if (!asc.get(i).equals(asc.get(i + 1))) {
                    List<Integer> sw = new ArrayList<>(asc);
                    Collections.swap(sw, i, i + 1);
                    unique.add(List.copyOf(sw));
                }
            }
        }
        return new ArrayList<>(unique);
    }

    private static List<Integer> alternatingOrder(List<Integer> asc, boolean lowFirst) {
        List<Integer> out = new ArrayList<>(asc.size());
        int lo = 0, hi = asc.size() - 1;
        boolean pickLo = lowFirst;
        while (lo <= hi) {
            out.add(pickLo ? asc.get(lo++) : asc.get(hi--));
            pickLo = !pickLo;
        }
        return List.copyOf(out);
    }

    private static void enumeratePermutations(List<Integer> sorted, LinkedHashSet<List<Integer>> out, int cap) {
        int n = sorted.size();
        boolean[] used = new boolean[n];
        List<Integer> cur = new ArrayList<>(n);
        backtrackPerm(sorted, used, cur, out, cap);
    }

    private static void backtrackPerm(List<Integer> sorted, boolean[] used, List<Integer> cur,
                                      LinkedHashSet<List<Integer>> out, int cap) {
        if (out.size() >= cap) return;
        if (cur.size() == sorted.size()) {
            out.add(List.copyOf(cur));
            return;
        }
        int prevVal = Integer.MIN_VALUE;
        for (int i = 0; i < sorted.size(); i++) {
            if (used[i]) continue;
            int val = sorted.get(i);
            if (val == prevVal) continue;
            prevVal = val;
            used[i] = true;
            cur.add(val);
            backtrackPerm(sorted, used, cur, out, cap);
            cur.remove(cur.size() - 1);
            used[i] = false;
            if (out.size() >= cap) return;
        }
    }

    private static List<Integer> greedyAlignedPermutation(
            List<Integer> asc, Set<Integer> targets, int leftTrimMm, int kerfMm, boolean preferLargeOnTie) {
        List<Integer> rem = new ArrayList<>(asc);
        List<Integer> out = new ArrayList<>(asc.size());
        int cursor = Math.max(0, leftTrimMm);
        int safeKerf = Math.max(0, kerfMm);
        while (!rem.isEmpty()) {
            int bestIdx = 0;
            boolean bestHit = false;
            int bestWidth = rem.get(0);
            for (int i = 0; i < rem.size(); i++) {
                int w = rem.get(i);
                boolean hit = targets.contains(cursor + w);
                if (hit && !bestHit) {
                    bestHit = true; bestIdx = i; bestWidth = w;
                } else if (hit == bestHit) {
                    if (preferLargeOnTie ? (w > bestWidth) : (w < bestWidth)) {
                        bestIdx = i; bestWidth = w;
                    }
                }
            }
            int picked = rem.remove(bestIdx);
            out.add(picked);
            cursor += picked + (rem.isEmpty() ? 0 : safeKerf);
        }
        return List.copyOf(out);
    }

    private static ViterbiResult solveViterbi(List<List<Set<Integer>>> candKnives, int[] order) {
        int n = order.length;
        int[][] dp = new int[n][];
        int[][] prev = new int[n][];

        int k0 = candKnives.get(order[0]).size();
        dp[0] = new int[k0];
        prev[0] = new int[k0];
        Arrays.fill(prev[0], -1);

        for (int t = 1; t < n; t++) {
            List<Set<Integer>> curList = candKnives.get(order[t]);
            List<Set<Integer>> prevList = candKnives.get(order[t - 1]);
            int kc = curList.size();
            int kp = prevList.size();
            dp[t] = new int[kc];
            prev[t] = new int[kc];
            for (int c = 0; c < kc; c++) {
                int bestCost = Integer.MAX_VALUE;
                int bestP = 0;
                Set<Integer> curSet = curList.get(c);
                for (int p = 0; p < kp; p++) {
                    int cost = dp[t - 1][p] + KnifeSetupSequenceOptimizer.transitionCost(prevList.get(p), curSet);
                    if (cost < bestCost) {
                        bestCost = cost;
                        bestP = p;
                    }
                }
                dp[t][c] = bestCost;
                prev[t][c] = bestP;
            }
        }

        int bestLast = 0;
        int bestTotal = dp[n - 1][0];
        for (int c = 1; c < dp[n - 1].length; c++) {
            if (dp[n - 1][c] < bestTotal) {
                bestTotal = dp[n - 1][c];
                bestLast = c;
            }
        }

        int[] chosen = new int[n];
        int cur = bestLast;
        for (int t = n - 1; t >= 0; t--) {
            chosen[t] = cur;
            cur = prev[t][cur];
        }
        return new ViterbiResult(bestTotal, chosen);
    }

    private static int[] nearestNeighbor(int start, int[][] dist) {
        int n = dist.length;
        boolean[] vis = new boolean[n];
        int[] order = new int[n];
        order[0] = start;
        vis[start] = true;
        for (int step = 1; step < n; step++) {
            int cur = order[step - 1];
            int best = -1, bestD = Integer.MAX_VALUE;
            for (int cand = 0; cand < n; cand++) {
                if (!vis[cand] && dist[cur][cand] < bestD) {
                    bestD = dist[cur][cand];
                    best = cand;
                }
            }
            order[step] = best;
            vis[best] = true;
        }
        return order;
    }

    private static int[] mospGreedyOrder(int start, List<Set<String>> stackKeys, int[][] minDist) {
        int n = stackKeys.size();
        Map<String, Integer> remCount = new HashMap<>();
        for (Set<String> ks : stackKeys) {
            for (String k : ks) remCount.merge(k, 1, Integer::sum);
        }
        boolean[] vis = new boolean[n];
        int[] order = new int[n];
        Set<String> open = new HashSet<>();

        int cur = start;
        for (int step = 0; step < n; step++) {
            order[step] = cur;
            vis[cur] = true;
            for (String k : stackKeys.get(cur)) {
                open.add(k);
                int left = remCount.merge(k, -1, Integer::sum);
                if (left <= 0) open.remove(k);
            }
            if (step + 1 == n) break;

            int bestNext = -1;
            int bestNewOpen = Integer.MAX_VALUE;
            int bestClosings = -1;
            int bestEdge = Integer.MAX_VALUE;
            for (int cand = 0; cand < n; cand++) {
                if (vis[cand]) continue;
                int newOpen = 0;
                int closings = 0;
                for (String k : stackKeys.get(cand)) {
                    if (!open.contains(k)) newOpen++;
                    if (remCount.getOrDefault(k, 0) == 1) closings++;
                }
                int edge = minDist[cur][cand];
                boolean better = newOpen < bestNewOpen
                        || (newOpen == bestNewOpen && closings > bestClosings)
                        || (newOpen == bestNewOpen && closings == bestClosings && edge < bestEdge);
                if (better) {
                    bestNext = cand;
                    bestNewOpen = newOpen;
                    bestClosings = closings;
                    bestEdge = edge;
                }
            }
            cur = bestNext;
        }
        return order;
    }

    private static int[] refineOrderFast(
            int[] init, List<SlittingResult.Pattern> patterns, int[][] minDist, Integer maxOpenStacksLimit) {
        int[] cur = init.clone();
        int n = cur.length;
        SeqScore curScore = fastScore(cur, patterns, minDist, maxOpenStacksLimit);
        boolean improved = true;
        int rounds = 0;
        while (improved && rounds < 20) {
            improved = false;
            rounds++;
            // 2-Opt reversals
            for (int i = 0; i < n - 1; i++) {
                for (int j = i + 1; j < n; j++) {
                    reverseSegment(cur, i, j);
                    SeqScore sc = fastScore(cur, patterns, minDist, maxOpenStacksLimit);
                    if (sc.compareTo(curScore) < 0) {
                        curScore = sc;
                        improved = true;
                    } else {
                        reverseSegment(cur, i, j);
                    }
                }
            }
            // Single-element relocate moves
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    if (i == j) continue;
                    int[] moved = relocate(cur, i, j);
                    SeqScore sc = fastScore(moved, patterns, minDist, maxOpenStacksLimit);
                    if (sc.compareTo(curScore) < 0) {
                        cur = moved;
                        curScore = sc;
                        improved = true;
                        break;
                    }
                }
            }
        }
        return cur;
    }

    private static SeqScore fastScore(int[] order, List<SlittingResult.Pattern> patterns,
                                      int[][] minDist, Integer maxOpenStacksLimit) {
        int lbKnife = 0;
        for (int i = 0; i + 1 < order.length; i++) lbKnife += minDist[order[i]][order[i + 1]];
        OpenStackMetrics st = evaluateOpenStacks(patterns, order);
        return scoreOf(lbKnife, st, maxOpenStacksLimit);
    }

    private static int violationOf(int maxOpen, Integer limit) {
        return (limit != null && maxOpen > limit) ? (maxOpen - limit) : 0;
    }

    private static SeqScore scoreOf(int knifeChanges, OpenStackMetrics st, Integer limit) {
        return new SeqScore(violationOf(st.maxOpenStacks(), limit), knifeChanges, st.maxOpenStacks(), st.totalOpenStackSpan());
    }

    private static void reverseSegment(int[] arr, int i, int j) {
        while (i < j) {
            int tmp = arr[i]; arr[i] = arr[j]; arr[j] = tmp;
            i++; j--;
        }
    }

    private static int[] relocate(int[] arr, int from, int to) {
        int[] out = arr.clone();
        int val = out[from];
        if (from < to) {
            System.arraycopy(out, from + 1, out, from, to - from);
        } else {
            System.arraycopy(out, to, out, to + 1, from - to);
        }
        out[to] = val;
        return out;
    }

    private static int[] mapOrderByReference(List<SlittingResult.Pattern> orig, List<SlittingResult.Pattern> reordered) {
        int n = orig.size();
        boolean[] used = new boolean[n];
        int[] idx = new int[n];
        for (int t = 0; t < n; t++) {
            SlittingResult.Pattern target = reordered.get(t);
            int match = -1;
            for (int i = 0; i < n; i++) {
                if (!used[i] && orig.get(i) == target) { match = i; break; }
            }
            if (match < 0) {
                for (int i = 0; i < n; i++) {
                    if (!used[i] && orig.get(i).equals(target)) { match = i; break; }
                }
            }
            if (match < 0) {
                for (int i = 0; i < n; i++) { if (!used[i]) { match = i; break; } }
            }
            used[match] = true;
            idx[t] = match;
        }
        return idx;
    }
}
