package com.example.cutdemotwo.algorithm.slitting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 零超产批量规整（{@code ZERO_OVER_EVEN}）前置分解器：
 * 1. 极小偶数需求（{@code 0 < d_i < minReps} 且为偶数）紧凑合切预打包（<= 2 组）；
 * 2. GF(2) 异或最小基搜索（r = 1 -> 2 -> 3 + 确定性贪心兜底），以极少组大批量奇数车中和所有奇数需求。
 */
final class SlittingParityDecomposer {
    private static final int MAX_PREPACK_PATTERNS = 2;
    private static final int MAX_BUCKET_REPS = 3;
    private static final int MAX_TRIPLE_BUCKETS = 220;
    private static final int MAX_GREEDY_ODD_PATTERNS = 6;

    private SlittingParityDecomposer() {}

    record OddNeutralizationCandidate(
            List<SlittingBatchRegularizationPlanner.PatternUsage> oddPatterns,
            int[] remainingDemands,
            int patternCount,
            int awkwardSmallCount,
            int smallOddCount,
            long totalSlackWaste,
            int minOddReps
    ) {}

    private record BucketCol(
            int col,
            int slack,
            int maxOddCap,
            int oddTargetHits,
            boolean supportsLargeOdd
    ) {}

    /** Step 1：将所有 0 < d_i < minReps 且为偶数的极小宽幅用尽量少（<=2 组）高利用率偶数花型预先合切打包。 */
    static boolean prepackSmallEvenDemands(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] rem,
            int minReps,
            int maxWidthMm,
            List<SlittingBatchRegularizationPlanner.PatternUsage> outPrepacked
    ) {
        int m = ep.widthCount();
        for (int round = 0; round < MAX_PREPACK_PATTERNS; round++) {
            boolean[] isSmallEven = new boolean[m];
            int smallCount = 0;
            for (int i = 0; i < m; i++) {
                if (rem[i] > 0 && rem[i] < minReps && (rem[i] & 1) == 0) {
                    isSmallEven[i] = true;
                    smallCount++;
                }
            }
            if (smallCount == 0) {
                return true;
            }

            int bestCol = -1;
            int bestRep = 0;
            int bestCoveredSmall = 0;
            int bestNewSmallCreated = Integer.MAX_VALUE;
            int bestSlack = Integer.MAX_VALUE;
            int bestMinOtherAfter = -1;

            int n = ep.patternCount();
            for (int col = 0; col < n; col++) {
                int s = ep.colPtr()[col];
                int e = ep.colPtr()[col + 1];
                int coveredSmall = 0;
                int minSmallRep = Integer.MAX_VALUE;
                for (int idx = s; idx < e; idx++) {
                    int r = ep.rowIdx()[idx];
                    int cnt = ep.rowVal()[idx];
                    if (isSmallEven[r]) {
                        int cap = rem[r] / cnt;
                        if (cap <= 0 || (cap & 1) != 0) {
                            coveredSmall = 0;
                            break;
                        }
                        coveredSmall++;
                        if (cap < minSmallRep) {
                            minSmallRep = cap;
                        }
                    }
                }
                if (coveredSmall == 0 || minSmallRep <= 0 || (minSmallRep & 1) != 0) {
                    continue;
                }
                int rep = minSmallRep;
                boolean feasible = true;
                int newSmallCreated = 0;
                int minOtherAfter = Integer.MAX_VALUE;
                for (int idx = s; idx < e; idx++) {
                    int r = ep.rowIdx()[idx];
                    int cnt = ep.rowVal()[idx];
                    int after = rem[r] - cnt * rep;
                    if (after < 0) {
                        feasible = false;
                        break;
                    }
                    if (!isSmallEven[r]) {
                        if (rem[r] >= minReps && after > 0 && after < minReps && (after & 1) == 0) {
                            newSmallCreated++;
                        }
                        if (after < minOtherAfter) {
                            minOtherAfter = after;
                        }
                    }
                }
                if (!feasible) {
                    continue;
                }
                int slack = Math.max(0, maxWidthMm - ep.pieceWidths()[col]);
                if (minOtherAfter == Integer.MAX_VALUE) {
                    minOtherAfter = Integer.MAX_VALUE / 2;
                }
                boolean better = bestCol < 0
                        || coveredSmall > bestCoveredSmall
                        || (coveredSmall == bestCoveredSmall && newSmallCreated < bestNewSmallCreated)
                        || (coveredSmall == bestCoveredSmall && newSmallCreated == bestNewSmallCreated && slack < bestSlack)
                        || (coveredSmall == bestCoveredSmall && newSmallCreated == bestNewSmallCreated && slack == bestSlack
                        && minOtherAfter > bestMinOtherAfter);
                if (better) {
                    bestCol = col;
                    bestRep = rep;
                    bestCoveredSmall = coveredSmall;
                    bestNewSmallCreated = newSmallCreated;
                    bestSlack = slack;
                    bestMinOtherAfter = minOtherAfter;
                }
            }
            if (bestCol < 0) {
                return false;
            }
            applyColumn(ep, bestCol, bestRep, rem);
            outPrepacked.add(toPatternUsage(ep, bestCol, bestRep));
        }

        for (int i = 0; i < m; i++) {
            if (rem[i] > 0 && rem[i] < minReps && (rem[i] & 1) == 0) {
                return false;
            }
        }
        return true;
    }

    /** Step 2：GF(2) 异或最小基搜索（r = 1 -> 2 -> 3 + 确定性贪心兜底）。 */
    static List<OddNeutralizationCandidate> findOddNeutralizationCandidates(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] rem,
            int minReps,
            int maxWidthMm
    ) {
        return findOddNeutralizationCandidates(ep, rem, minReps, maxWidthMm, -1);
    }

    /** Step 2：带目标奇偶性约束的 GF(2) 异或最小基搜索（requiredOddGroupParity: -1不限, 0偶, 1奇）。 */
    static List<OddNeutralizationCandidate> findOddNeutralizationCandidates(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] rem,
            int minReps,
            int maxWidthMm,
            int requiredOddGroupParity
    ) {
        int m = ep.widthCount();
        BitSet targetMask = new BitSet(m);
        int oddWidthCount = 0;
        int minOddDemand = Integer.MAX_VALUE;
        for (int i = 0; i < m; i++) {
            if ((rem[i] & 1) != 0) {
                targetMask.set(i);
                oddWidthCount++;
                if (rem[i] < minOddDemand) {
                    minOddDemand = rem[i];
                }
            }
        }
        if (oddWidthCount == 0) {
            return List.of(new OddNeutralizationCandidate(
                    List.of(), rem.clone(), 0, 0, 0, 0L, Integer.MAX_VALUE));
        }

        int desiredMinOdd = Math.max(minReps + 1, 5);
        int n = ep.patternCount();
        Map<BitSet, List<BucketCol>> buckets = new LinkedHashMap<>();

        for (int col = 0; col < n; col++) {
            int s = ep.colPtr()[col];
            int e = ep.colPtr()[col + 1];
            BitSet mask = new BitSet(m);
            int maxCap = Integer.MAX_VALUE;
            int oddHits = 0;
            for (int idx = s; idx < e; idx++) {
                int r = ep.rowIdx()[idx];
                int cnt = ep.rowVal()[idx];
                int cap = rem[r] / cnt;
                if (cap < maxCap) {
                    maxCap = cap;
                }
                if ((cnt & 1) != 0) {
                    mask.set(r);
                    if (targetMask.get(r)) {
                        oddHits++;
                    }
                }
            }
            if (mask.isEmpty() || maxCap < 1) {
                continue;
            }
            int maxOddCap = (maxCap & 1) != 0 ? maxCap : maxCap - 1;
            if (maxOddCap < 1) {
                continue;
            }
            int slack = Math.max(0, maxWidthMm - ep.pieceWidths()[col]);
            BucketCol bc = new BucketCol(col, slack, maxOddCap, oddHits, maxOddCap >= desiredMinOdd);
            List<BucketCol> list = buckets.computeIfAbsent(mask, k -> new ArrayList<>(MAX_BUCKET_REPS + 1));
            insertTopBucketCol(list, bc);
        }

        List<OddNeutralizationCandidate> found = new ArrayList<>();

        // 1. r = 1：单组奇数车直接中和
        List<BucketCol> exactOne = buckets.get(targetMask);
        if (exactOne != null) {
            for (BucketCol bc : exactOne) {
                OddNeutralizationCandidate c = evaluateOddCombo(
                        new int[]{bc.col()}, new int[]{bc.maxOddCap()}, ep, rem, minReps, desiredMinOdd, maxWidthMm);
                if (c != null) found.add(c);
            }
        }

        // 2. r = 2：全量桶 O(|B|) 哈希 Meet-in-the-Middle 配对 v1 ^ v2 == targetMask
        if (found.isEmpty() || found.stream().noneMatch(c -> c.awkwardSmallCount() == 0 && c.smallOddCount() == 0)) {
            List<Map.Entry<BitSet, List<BucketCol>>> entries = new ArrayList<>(buckets.entrySet());
            Map<BitSet, Integer> maskIndex = new HashMap<>(entries.size() * 2);
            for (int i = 0; i < entries.size(); i++) {
                maskIndex.put(entries.get(i).getKey(), i);
            }
            for (int i = 0; i < entries.size(); i++) {
                BitSet v2 = (BitSet) entries.get(i).getKey().clone();
                v2.xor(targetMask);
                Integer jObj = maskIndex.get(v2);
                if (jObj == null || jObj <= i) continue;
                for (BucketCol c1 : entries.get(i).getValue()) {
                    for (BucketCol c2 : entries.get(jObj).getValue()) {
                        OddNeutralizationCandidate cand = evaluateOddCombo(
                                new int[]{c1.col(), c2.col()},
                                new int[]{c1.maxOddCap(), c2.maxOddCap()},
                                ep, rem, minReps, desiredMinOdd, maxWidthMm);
                        if (cand != null) found.add(cand);
                    }
                }
            }
        }

        // 3. r = 3：未找到洁净大批量组合，或需要奇数组数匹配总车数奇偶性时，在 Top 220 高质量桶上搜 3 组异或
        final int minOddThreshold = minOddDemand;
        boolean hasCleanTwoOrLess = found.stream().anyMatch(
                c -> c.awkwardSmallCount() == 0 && (minOddThreshold < desiredMinOdd || c.smallOddCount() == 0));
        boolean needTripleForParity = (requiredOddGroupParity == 1)
                && found.stream().noneMatch(c -> (c.patternCount() & 1) == 1);
        if (!hasCleanTwoOrLess || needTripleForParity) {
            List<Map.Entry<BitSet, List<BucketCol>>> topBuckets = new ArrayList<>(buckets.entrySet());
            topBuckets.sort(Comparator
                    .comparingInt((Map.Entry<BitSet, List<BucketCol>> e) -> e.getValue().get(0).supportsLargeOdd() ? 0 : 1)
                    .thenComparingInt(e -> -e.getValue().get(0).oddTargetHits())
                    .thenComparingInt(e -> e.getValue().get(0).slack()));
            int limit = Math.min(MAX_TRIPLE_BUCKETS, topBuckets.size());
            List<Map.Entry<BitSet, List<BucketCol>>> allEntries = new ArrayList<>(buckets.entrySet());
            Map<BitSet, Integer> allIndex = new HashMap<>(allEntries.size() * 2);
            for (int i = 0; i < allEntries.size(); i++) allIndex.put(allEntries.get(i).getKey(), i);

            for (int i = 0; i < limit; i++) {
                BucketCol c1 = topBuckets.get(i).getValue().get(0);
                BitSet v1 = topBuckets.get(i).getKey();
                for (int j = i + 1; j < limit; j++) {
                    BucketCol c2 = topBuckets.get(j).getValue().get(0);
                    BitSet v3 = (BitSet) v1.clone();
                    v3.xor(topBuckets.get(j).getKey());
                    v3.xor(targetMask);
                    Integer kObj = allIndex.get(v3);
                    if (kObj == null) continue;
                    BucketCol c3 = allEntries.get(kObj).getValue().get(0);
                    if (c3.col() == c1.col() || c3.col() == c2.col()) continue;
                    OddNeutralizationCandidate cand = evaluateOddCombo(
                            new int[]{c1.col(), c2.col(), c3.col()},
                            new int[]{c1.maxOddCap(), c2.maxOddCap(), c3.maxOddCap()},
                            ep, rem, minReps, desiredMinOdd, maxWidthMm);
                    if (cand != null) found.add(cand);
                }
            }
        }

        // 4. 兜底：若奇数宽幅过多导致 r <= 3 均无解，执行确定性 GF(2) 贪心覆盖（最多 6 组）
        if (found.isEmpty()) {
            OddNeutralizationCandidate greedy = greedyOddNeutralization(
                    ep, rem, targetMask, minReps, desiredMinOdd, maxWidthMm);
            if (greedy != null) found.add(greedy);
        }

        found.sort(Comparator
                .comparingInt((OddNeutralizationCandidate c) -> requiredOddGroupParity >= 0
                        ? (((c.patternCount() & 1) == requiredOddGroupParity) ? 0 : 1)
                        : 0)
                .thenComparingInt(OddNeutralizationCandidate::awkwardSmallCount)
                .thenComparingInt(OddNeutralizationCandidate::smallOddCount)
                .thenComparingInt(OddNeutralizationCandidate::patternCount)
                .thenComparingLong(OddNeutralizationCandidate::totalSlackWaste)
                .thenComparingInt(c -> -c.minOddReps()));
        return found;
    }

    private static void insertTopBucketCol(List<BucketCol> list, BucketCol bc) {
        list.add(bc);
        list.sort(Comparator
                .comparingInt((BucketCol c) -> c.supportsLargeOdd() ? 0 : 1)
                .thenComparingInt(BucketCol::slack)
                .thenComparingInt(c -> -c.maxOddCap())
                .thenComparingInt(BucketCol::col));
        if (list.size() > MAX_BUCKET_REPS) {
            list.remove(list.size() - 1);
        }
    }

    private static OddNeutralizationCandidate evaluateOddCombo(
            int[] cols,
            int[] maxCaps,
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] rem,
            int minReps,
            int desiredMinOdd,
            int maxWidthMm
    ) {
        int r = cols.length;
        int[][] repChoices = new int[r][];
        for (int j = 0; j < r; j++) {
            repChoices[j] = buildOddRepChoices(maxCaps[j], desiredMinOdd, ep.pieceWidths()[cols[j]] == maxWidthMm);
            if (repChoices[j].length == 0) return null;
        }
        int[] chosen = new int[r];
        OddNeutralizationCandidate[] bestHolder = new OddNeutralizationCandidate[1];
        searchBestOddReps(0, cols, repChoices, chosen, ep, rem, minReps, desiredMinOdd, maxWidthMm, bestHolder);
        return bestHolder[0];
    }

    private static int[] buildOddRepChoices(int maxOddCap, int desiredMinOdd, boolean zeroSlack) {
        int[] raw = new int[6];
        int len = 0;
        if (maxOddCap >= desiredMinOdd) {
            int[] preferred = zeroSlack
                    ? new int[]{desiredMinOdd + 2, desiredMinOdd, desiredMinOdd + 4, maxOddCap}
                    : new int[]{desiredMinOdd, desiredMinOdd + 2, desiredMinOdd + 4, maxOddCap};
            for (int v : preferred) {
                int odd = (v & 1) != 0 ? v : v - 1;
                if (odd >= desiredMinOdd && odd <= maxOddCap && !containsInt(raw, len, odd)) {
                    raw[len++] = odd;
                }
            }
        }
        if (len == 0 && maxOddCap >= 1) {
            for (int v = maxOddCap; v >= 1 && len < 3; v -= 2) {
                if (!containsInt(raw, len, v)) raw[len++] = v;
            }
        }
        return Arrays.copyOf(raw, len);
    }

    private static boolean containsInt(int[] arr, int len, int val) {
        for (int i = 0; i < len; i++) {
            if (arr[i] == val) return true;
        }
        return false;
    }

    private static void searchBestOddReps(
            int depth,
            int[] cols,
            int[][] repChoices,
            int[] chosen,
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] rem,
            int minReps,
            int desiredMinOdd,
            int maxWidthMm,
            OddNeutralizationCandidate[] bestHolder
    ) {
        int r = cols.length;
        if (depth == r) {
            int[] after = rem.clone();
            long slackWaste = 0L;
            int smallOdd = 0;
            int minOdd = Integer.MAX_VALUE;
            for (int j = 0; j < r; j++) {
                int col = cols[j];
                int rep = chosen[j];
                if (rep < desiredMinOdd) smallOdd++;
                if (rep < minOdd) minOdd = rep;
                slackWaste += (long) rep * Math.max(0, maxWidthMm - ep.pieceWidths()[col]);
                for (int idx = ep.colPtr()[col]; idx < ep.colPtr()[col + 1]; idx++) {
                    int row = ep.rowIdx()[idx];
                    after[row] -= ep.rowVal()[idx] * rep;
                    if (after[row] < 0) return;
                }
            }
            int awkwardSmall = 0;
            for (int v : after) {
                if ((v & 1) != 0) return;
                if (v > 0 && v < minReps) awkwardSmall++;
            }
            OddNeutralizationCandidate cur = bestHolder[0];
            boolean better = cur == null
                    || awkwardSmall < cur.awkwardSmallCount()
                    || (awkwardSmall == cur.awkwardSmallCount() && smallOdd < cur.smallOddCount())
                    || (awkwardSmall == cur.awkwardSmallCount() && smallOdd == cur.smallOddCount()
                    && slackWaste < cur.totalSlackWaste())
                    || (awkwardSmall == cur.awkwardSmallCount() && smallOdd == cur.smallOddCount()
                    && slackWaste == cur.totalSlackWaste() && minOdd > cur.minOddReps());
            if (better) {
                List<SlittingBatchRegularizationPlanner.PatternUsage> oddPats = new ArrayList<>(r);
                for (int j = 0; j < r; j++) {
                    oddPats.add(toPatternUsage(ep, cols[j], chosen[j]));
                }
                bestHolder[0] = new OddNeutralizationCandidate(
                        oddPats, after, r, awkwardSmall, smallOdd, slackWaste, minOdd);
            }
            return;
        }
        for (int rep : repChoices[depth]) {
            chosen[depth] = rep;
            searchBestOddReps(depth + 1, cols, repChoices, chosen, ep, rem, minReps, desiredMinOdd, maxWidthMm, bestHolder);
        }
    }

    private static OddNeutralizationCandidate greedyOddNeutralization(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int[] rem,
            BitSet initialTarget,
            int minReps,
            int desiredMinOdd,
            int maxWidthMm
    ) {
        int[] work = rem.clone();
        BitSet curTarget = (BitSet) initialTarget.clone();
        List<SlittingBatchRegularizationPlanner.PatternUsage> picked = new ArrayList<>();
        long totalSlack = 0L;
        int smallOdd = 0;
        int minOdd = Integer.MAX_VALUE;

        for (int step = 0; step < MAX_GREEDY_ODD_PATTERNS && !curTarget.isEmpty(); step++) {
            int bestCol = -1;
            int bestRep = 0;
            int bestNetReduce = 0;
            int bestSlack = Integer.MAX_VALUE;
            int n = ep.patternCount();
            for (int col = 0; col < n; col++) {
                int s = ep.colPtr()[col];
                int e = ep.colPtr()[col + 1];
                int maxCap = Integer.MAX_VALUE;
                int netReduce = 0;
                for (int idx = s; idx < e; idx++) {
                    int row = ep.rowIdx()[idx];
                    int cnt = ep.rowVal()[idx];
                    int cap = work[row] / cnt;
                    if (cap < maxCap) maxCap = cap;
                    if ((cnt & 1) != 0) {
                        netReduce += curTarget.get(row) ? 1 : -1;
                    }
                }
                if (netReduce <= 0 || maxCap < 1) continue;
                int maxOdd = (maxCap & 1) != 0 ? maxCap : maxCap - 1;
                if (maxOdd < 1) continue;
                int rep = maxOdd >= desiredMinOdd ? desiredMinOdd : maxOdd;
                int slack = Math.max(0, maxWidthMm - ep.pieceWidths()[col]);
                if (bestCol < 0 || netReduce > bestNetReduce
                        || (netReduce == bestNetReduce && slack < bestSlack)) {
                    bestCol = col;
                    bestRep = rep;
                    bestNetReduce = netReduce;
                    bestSlack = slack;
                }
            }
            if (bestCol < 0) return null;
            applyColumn(ep, bestCol, bestRep, work);
            picked.add(toPatternUsage(ep, bestCol, bestRep));
            totalSlack += (long) bestRep * bestSlack;
            if (bestRep < desiredMinOdd) smallOdd++;
            if (bestRep < minOdd) minOdd = bestRep;
            curTarget.clear();
            for (int i = 0; i < work.length; i++) {
                if ((work[i] & 1) != 0) curTarget.set(i);
            }
        }
        if (!curTarget.isEmpty()) return null;
        int awkward = 0;
        for (int v : work) {
            if (v > 0 && v < minReps) awkward++;
        }
        return new OddNeutralizationCandidate(picked, work, picked.size(), awkward, smallOdd, totalSlack, minOdd);
    }

    private static void applyColumn(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int col,
            int reps,
            int[] rem
    ) {
        for (int idx = ep.colPtr()[col]; idx < ep.colPtr()[col + 1]; idx++) {
            rem[ep.rowIdx()[idx]] -= ep.rowVal()[idx] * reps;
        }
    }

    private static SlittingBatchRegularizationPlanner.PatternUsage toPatternUsage(
            HighsPatternEnumerator.EnumeratedPatterns ep,
            int col,
            int reps
    ) {
        int s = ep.colPtr()[col];
        int e = ep.colPtr()[col + 1];
        int len = e - s;
        int[] sw = new int[len];
        int[] sc = new int[len];
        for (int i = 0; i < len; i++) {
            sw[i] = ep.widths()[ep.rowIdx()[s + i]];
            sc[i] = ep.rowVal()[s + i];
        }
        return new SlittingBatchRegularizationPlanner.PatternUsage(
                ep.rollWidths()[col], ep.pieceWidths()[col], sw, sc, reps);
    }
}
