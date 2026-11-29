package changyang.cut.apsmodule.generator.NewSolver.report;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import changyang.cut.apsmodule.generator.NewSolver.config.SolverRuntimeProperties;
import changyang.cut.apsmodule.generator.NewSolver.model.PatternCandidate;
import changyang.cut.apsmodule.generator.NewSolver.model.SolverResult;

import java.io.Closeable;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 可开关求解摘要报告写入器（默认关闭不落盘，仅在显式开启 cutting.report.enabled=true 时写文件）。
 */
public class SolveReportWriter implements Closeable {

    public static final String ENABLED_PROPERTY = "cutting.report.enabled";
    public static final String LOG_DIR_PROPERTY = "cutting.report.dir";

    private static final Logger log = LoggerFactory.getLogger(SolveReportWriter.class);
    private static final String LOG_DIR = "logs";
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private static final DateTimeFormatter DISPLAY_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PrintWriter writer;
    private final long requestStartMs;
    private final String filePath;

    private int startedGroups;
    private int solvedGroups;
    private int failedGroups;
    private long totalWasteMm;
    private int totalRolls;

    private SolveReportWriter(PrintWriter writer, String filePath) {
        this.writer = writer;
        this.filePath = filePath;
        this.requestStartMs = System.currentTimeMillis();
    }

    public static SolveReportWriter disabled() {
        return new SolveReportWriter(new PrintWriter(OutputStream.nullOutputStream()), "disabled");
    }

    public static SolveReportWriter create() {
        if (!SolverRuntimeProperties.getBoolean(ENABLED_PROPERTY, false)) {
            return disabled();
        }
        try {
            String configuredDir = SolverRuntimeProperties.get(LOG_DIR_PROPERTY, LOG_DIR);
            Path dir = Paths.get(configuredDir == null || configuredDir.isBlank() ? LOG_DIR : configuredDir.trim());
            Files.createDirectories(dir);
            String timestamp = LocalDateTime.now().format(FILE_TS);
            Path path = dir.resolve("solve-report-" + timestamp + ".txt");
            PrintWriter writer = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8));
            SolveReportWriter report = new SolveReportWriter(writer, path.toString());
            report.writeln("NEW SOLVER REPORT (%s)", LocalDateTime.now().format(DISPLAY_TS));
            return report;
        } catch (Exception e) {
            log.warn("Cannot create solve report file, reporting is disabled: {}", e.getMessage());
            return disabled();
        }
    }

    public void beginGroup(
            String groupKey,
            List<?> items,
            Map<Integer, Integer> demands,
            Set<Integer> allowOverSet,
            int totalGroups) {
        startedGroups++;
        writeln("GROUP %d/%d: %s (rows=%d, widths=%d, allowOver=%s)",
                startedGroups, totalGroups, groupKey,
                items == null ? 0 : items.size(),
                demands.size(),
                allowOverSet == null || allowOverSet.isEmpty() ? "-" : allowOverSet.stream()
                        .sorted().map(w -> w + "mm").collect(Collectors.joining(",")));
    }

    public void writeGroupResult(
            String selectedName,
            SolverResult result,
            int totalWidth,
            long groupElapsedMs) {
        solvedGroups++;
        totalWasteMm += result.getTotalWaste();
        totalRolls += result.getTotalRolls();
        writeln("Selected: %s | rolls=%d | patterns=%d | waste=%dmm | over=%d | elapsed=%dms",
                selectedName, result.getTotalRolls(), result.getPatternCount(),
                result.getTotalWaste(), result.getTotalOverProduction(), groupElapsedMs);
        result.getSolution().entrySet().stream()
                .sorted(Comparator.<Map.Entry<PatternCandidate, Integer>>comparingInt(Map.Entry::getValue)
                        .reversed()
                        .thenComparing(e -> e.getKey().signature()))
                .forEach(entry -> writeln("  %4d rolls | rollWidth=%4dmm | waste=%4dmm | %s",
                        entry.getValue(),
                        entry.getKey().getRollWidth(),
                        entry.getKey().getRealWaste(totalWidth),
                        formatPattern(entry.getKey())));
    }

    public void writeGroupFailure(String groupKey, String reason, long groupElapsedMs) {
        failedGroups++;
        writeln("Group failed: %s (%s, %dms)", groupKey, reason, groupElapsedMs);
    }

    public void writeSummary(int totalInstructions) {
        long elapsedMs = System.currentTimeMillis() - requestStartMs;
        writeln("SUMMARY: groups=%d/%d (failed=%d), rolls=%d, waste=%dmm, instructions=%d, elapsed=%dms",
                solvedGroups, startedGroups, failedGroups, totalRolls, totalWasteMm, totalInstructions, elapsedMs);
        writer.flush();
    }

    public String getFilePath() {
        return filePath;
    }

    @Override
    public void close() {
        writer.flush();
        writer.close();
    }

    private String formatPattern(PatternCandidate pattern) {
        return pattern.getPattern().entrySet().stream()
                .sorted(Map.Entry.<Integer, Integer>comparingByKey().reversed())
                .map(e -> e.getValue() == 1 ? e.getKey() + "mm" : e.getKey() + "mm x " + e.getValue())
                .collect(Collectors.joining(" + "));
    }

    private void writeln(String format, Object... args) {
        writer.println(args.length == 0 ? format : String.format(format, args));
    }
}
