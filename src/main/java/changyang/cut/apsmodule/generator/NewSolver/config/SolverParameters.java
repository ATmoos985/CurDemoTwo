package changyang.cut.apsmodule.generator.NewSolver.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.service.SolverConfig;

import java.util.HashSet;
import java.util.Set;

public class SolverParameters {

    private static final Logger log = LoggerFactory.getLogger(SolverParameters.class);

    private int minRollWidth = 3200;
    private int maxRollWidth = 3500;
    private int stepSize = 10;
    private int totalWidth = 3580;

    private int totalOverCap = 50;
    private int topK = 3;
    private Set<Integer> forceAllowOverWidths = new HashSet<>();
    private double underPenalty = 1e6;

    private int maxIterations = 300;
    private int maxPatterns = 800;
    private int maxDistinctWidths = 4;

    private long timeoutMs = 120000;
    private long stage4TimeLimit = 30000;

    /**
     * A 层 MIP 固定确定性种子，确保同输入可复现。
     */
    private int aLayerScipSeed = 0;

    private boolean useOptimizedAssignment = true;
    private int minPatternUsage = 1;
    private int maxExtraRolls = 0;

    public int getMinRollWidth() {
        return minRollWidth;
    }

    public void setMinRollWidth(int minRollWidth) {
        this.minRollWidth = minRollWidth;
    }

    public int getMaxRollWidth() {
        return maxRollWidth;
    }

    public void setMaxRollWidth(int maxRollWidth) {
        this.maxRollWidth = maxRollWidth;
    }

    public int getStepSize() {
        return stepSize;
    }

    public void setStepSize(int stepSize) {
        this.stepSize = stepSize;
    }

    public int getTotalWidth() {
        return totalWidth;
    }

    public void setTotalWidth(int totalWidth) {
        this.totalWidth = totalWidth;
    }

    public int getTotalOverCap() {
        return totalOverCap;
    }

    public void setTotalOverCap(int totalOverCap) {
        this.totalOverCap = totalOverCap;
    }

    public int getTopK() {
        return topK;
    }

    public void setTopK(int topK) {
        this.topK = topK;
    }

    public Set<Integer> getForceAllowOverWidths() {
        return forceAllowOverWidths;
    }

    public void setForceAllowOverWidths(Set<Integer> forceAllowOverWidths) {
        this.forceAllowOverWidths = forceAllowOverWidths != null
                ? new HashSet<>(forceAllowOverWidths)
                : new HashSet<>();
    }

    public double getUnderPenalty() {
        return underPenalty;
    }

    public void setUnderPenalty(double underPenalty) {
        this.underPenalty = underPenalty;
    }

    public int getMaxIterations() {
        return maxIterations;
    }

    public void setMaxIterations(int maxIterations) {
        this.maxIterations = maxIterations;
    }

    public int getMaxPatterns() {
        return maxPatterns;
    }

    public void setMaxPatterns(int maxPatterns) {
        this.maxPatterns = maxPatterns;
    }

    public int getMaxDistinctWidths() {
        return maxDistinctWidths;
    }

    public void setMaxDistinctWidths(int maxDistinctWidths) {
        this.maxDistinctWidths = maxDistinctWidths;
    }

    public long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public long getStage4TimeLimit() {
        return stage4TimeLimit;
    }

    public void setStage4TimeLimit(long stage4TimeLimit) {
        this.stage4TimeLimit = stage4TimeLimit;
    }

    public int getALayerScipSeed() {
        return aLayerScipSeed;
    }

    public void setALayerScipSeed(int aLayerScipSeed) {
        this.aLayerScipSeed = aLayerScipSeed;
    }

    public boolean isUseOptimizedAssignment() {
        return useOptimizedAssignment;
    }

    public void setUseOptimizedAssignment(boolean useOptimizedAssignment) {
        this.useOptimizedAssignment = useOptimizedAssignment;
    }

    public int getMinPatternUsage() {
        return minPatternUsage;
    }

    public void setMinPatternUsage(int minPatternUsage) {
        this.minPatternUsage = Math.max(1, minPatternUsage);
    }

    public int getMaxExtraRolls() {
        return maxExtraRolls;
    }

    public void setMaxExtraRolls(int maxExtraRolls) {
        this.maxExtraRolls = Math.max(0, maxExtraRolls);
    }

    public void mergeFrom(SolverConfig config) {
        if (config == null) {
            sanitize();
            return;
        }

        this.minRollWidth = config.getMinWidth();
        this.maxRollWidth = config.getMaxWidth();
        this.stepSize = config.getStepSize();
        this.totalWidth = config.getTotalWidth();
        this.totalOverCap = config.getTotalOverCap();
        this.topK = config.getNewSolverTopK();
        this.forceAllowOverWidths = new HashSet<>(config.getForceAllowOverWidths());
        this.underPenalty = config.getNewSolverUnderPenalty();
        this.maxPatterns = config.getNewSolverMaxPatterns();
        this.maxDistinctWidths = config.getNewSolverMaxDistinctWidths();
        this.stage4TimeLimit = config.getNewSolverStage4TimeLimit();
        this.useOptimizedAssignment = config.isNewSolverUseOptimizedAssignment();
        this.minPatternUsage = config.getNewSolverMinPatternUsage();
        this.maxExtraRolls = config.getNewSolverMaxExtraRolls();

        if (config.getMaxIterations() > 0) {
            this.maxIterations = config.getMaxIterations();
        }
        if (config.getTimeoutMs() > 0) {
            this.timeoutMs = config.getTimeoutMs();
        }

        sanitize();
    }

    public static SolverParameters createDefault() {
        return new SolverParameters();
    }

    public SolverParameters copy() {
        SolverParameters copy = new SolverParameters();
        copy.minRollWidth = this.minRollWidth;
        copy.maxRollWidth = this.maxRollWidth;
        copy.stepSize = this.stepSize;
        copy.totalWidth = this.totalWidth;
        copy.totalOverCap = this.totalOverCap;
        copy.topK = this.topK;
        copy.forceAllowOverWidths = new HashSet<>(this.forceAllowOverWidths);
        copy.underPenalty = this.underPenalty;
        copy.maxIterations = this.maxIterations;
        copy.maxPatterns = this.maxPatterns;
        copy.maxDistinctWidths = this.maxDistinctWidths;
        copy.timeoutMs = this.timeoutMs;
        copy.stage4TimeLimit = this.stage4TimeLimit;
        copy.aLayerScipSeed = this.aLayerScipSeed;
        copy.useOptimizedAssignment = this.useOptimizedAssignment;
        copy.minPatternUsage = this.minPatternUsage;
        copy.maxExtraRolls = this.maxExtraRolls;
        copy.sanitize();
        return copy;
    }

    public void sanitize() {
        if (stepSize <= 0) {
            log.error("WARNING: Invalid stepSize <= 0, fallback to 10.");
            stepSize = 10;
        }
        if (forceAllowOverWidths == null) {
            forceAllowOverWidths = new HashSet<>();
        }
        if (minPatternUsage < 1) {
            minPatternUsage = 1;
        }
        if (maxExtraRolls < 0) {
            maxExtraRolls = 0;
        }
    }

    @Override
    public String toString() {
        return "SolverParameters{" +
                "minRollWidth=" + minRollWidth +
                ", maxRollWidth=" + maxRollWidth +
                ", totalOverCap=" + totalOverCap +
                ", topK=" + topK +
                ", forceAllowOverWidths=" + forceAllowOverWidths +
                ", maxPatterns=" + maxPatterns +
                ", maxDistinctWidths=" + maxDistinctWidths +
                ", underPenalty=" + underPenalty +
                ", maxIterations=" + maxIterations +
                ", timeoutMs=" + timeoutMs +
                ", stage4TimeLimit=" + stage4TimeLimit +
                ", useOptimizedAssignment=" + useOptimizedAssignment +
                ", minPatternUsage=" + minPatternUsage +
                ", maxExtraRolls=" + maxExtraRolls +
                '}';
    }
}
