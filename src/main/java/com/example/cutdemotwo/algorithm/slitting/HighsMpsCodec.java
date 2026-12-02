package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 原生 HiGHS 二进制的 Free MPS 序列化、命令行构建、解文件解析及临时目录清理辅助类。
 */
final class HighsMpsCodec {
    private HighsMpsCodec() {}

    record ParsedSolution(
            String status,
            boolean optimal,
            boolean feasible,
            double objective,
            double[] values
    ) {}

    /** 构造独立原生 highs 二进制标准命令行（MIP 选项通过 {@code --options_file} 传递）。 */
    static List<String> buildNativeCommand(
            Path binary,
            Path mpsFile,
            Path solFile,
            double timeLimitSec,
            Path optionsFile
    ) {
        double safeSec = Math.max(0.05, timeLimitSec);
        List<String> cmd = new ArrayList<>(14);
        cmd.add(binary.toString());
        cmd.add(mpsFile.toString());
        cmd.add("--time_limit");
        cmd.add(String.format(Locale.ROOT, "%.3f", safeSec));
        cmd.add("--random_seed=0");
        cmd.add("--threads=1");
        cmd.add("--presolve=on");
        if (optionsFile != null) {
            cmd.add("--options_file");
            cmd.add(optionsFile.toString());
        }
        cmd.add("--solution_file");
        cmd.add(solFile.toString());
        return cmd;
    }

    /** 写出标准 Free MPS 文件（支持连续 LP 与含 INTORG/INTEND + BV/UP 界的 MIP）。 */
    static void writeMps(
            Path mpsFile,
            String name,
            int numVars,
            int numRows,
            double[] obj,
            double[] lb,
            double[] ub,
            boolean[] integerVar,
            String[] rowSenseCodes,
            double[] rhs,
            int[] colPtr,
            int[] rowIdx,
            double[] rowVal,
            boolean mip
    ) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(mpsFile, StandardCharsets.UTF_8)) {
            w.write("NAME          ");
            w.write(name == null || name.isBlank() ? "SLITTING" : name);
            w.newLine();

            w.write("ROWS");
            w.newLine();
            w.write(" N  OBJ");
            w.newLine();
            for (int r = 0; r < numRows; r++) {
                w.write(' ');
                w.write(rowSenseCodes[r]);
                w.write("  R");
                w.write(Integer.toString(r));
                w.newLine();
            }

            w.write("COLUMNS");
            w.newLine();
            boolean inIntBlock = false;
            for (int j = 0; j < numVars; j++) {
                boolean isInt = mip && integerVar != null && integerVar[j];
                if (isInt && !inIntBlock) {
                    w.write("    INT00001  'MARKER'                 'INTORG'");
                    w.newLine();
                    inIntBlock = true;
                } else if (!isInt && inIntBlock) {
                    w.write("    INT00002  'MARKER'                 'INTEND'");
                    w.newLine();
                    inIntBlock = false;
                }
                String col = "X" + j;
                double c = obj[j];
                if (c != 0.0) {
                    writeMpsEntry(w, col, "OBJ", c);
                }
                int start = colPtr[j];
                int end = colPtr[j + 1];
                for (int k = start; k < end; k++) {
                    double val = rowVal[k];
                    if (val != 0.0) {
                        writeMpsEntry(w, col, "R" + rowIdx[k], val);
                    }
                }
            }
            if (inIntBlock) {
                w.write("    INT00002  'MARKER'                 'INTEND'");
                w.newLine();
            }

            w.write("RHS");
            w.newLine();
            for (int r = 0; r < numRows; r++) {
                double val = rhs[r];
                if (val != 0.0) {
                    writeMpsEntry(w, "RHS1", "R" + r, val);
                }
            }

            w.write("BOUNDS");
            w.newLine();
            for (int j = 0; j < numVars; j++) {
                String col = "X" + j;
                double lo = lb == null ? 0.0 : lb[j];
                double hi = ub == null ? Double.POSITIVE_INFINITY : ub[j];
                boolean isInt = mip && integerVar != null && integerVar[j];
                if (isInt && lo == 0.0 && hi == 1.0) {
                    w.write(" BV BND       ");
                    w.write(col);
                    w.newLine();
                    continue;
                }
                if (lo != 0.0) {
                    w.write(" LO BND       ");
                    w.write(col);
                    w.write("  ");
                    w.write(formatDouble(lo));
                    w.newLine();
                }
                if (Double.isFinite(hi)) {
                    w.write(" UP BND       ");
                    w.write(col);
                    w.write("  ");
                    w.write(formatDouble(hi));
                    w.newLine();
                } else if (isInt) {
                    w.write(" PL BND       ");
                    w.write(col);
                    w.newLine();
                }
            }
            w.write("ENDATA");
            w.newLine();
        }
    }

    private static void writeMpsEntry(BufferedWriter w, String col, String row, double val) throws IOException {
        w.write("    ");
        w.write(col);
        w.write("  ");
        w.write(row);
        w.write("  ");
        w.write(formatDouble(val));
        w.newLine();
    }

    private static String formatDouble(double val) {
        if (val == Math.rint(val) && Math.abs(val) < 1e15) {
            return Long.toString((long) val);
        }
        return String.format(Locale.ROOT, "%.12g", val);
    }

    /** 解析 HiGHS {@code --solution_file} 标准解文件。 */
    static ParsedSolution parseHighsSolution(String content, int numVars) {
        if (content == null || content.isBlank()) {
            return new ParsedSolution("ERROR", false, false, Double.NaN, new double[numVars]);
        }
        String modelStatus = "UNKNOWN";
        String primalStatus = "None";
        double objective = Double.NaN;
        double[] values = new double[numVars];
        boolean expectModelStatus = false;
        boolean expectPrimalStatus = false;
        boolean inColumns = false;

        for (String rawLine : content.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.equalsIgnoreCase("Model status")) {
                expectModelStatus = true;
                expectPrimalStatus = false;
                inColumns = false;
                continue;
            }
            if (expectModelStatus) {
                modelStatus = line;
                expectModelStatus = false;
                continue;
            }
            if (line.startsWith("# Primal solution values")) {
                expectPrimalStatus = true;
                inColumns = false;
                continue;
            }
            if (expectPrimalStatus && !line.startsWith("#")) {
                primalStatus = line;
                expectPrimalStatus = false;
                continue;
            }
            if (line.startsWith("Objective ")) {
                try {
                    objective = Double.parseDouble(line.substring("Objective ".length()).trim());
                } catch (NumberFormatException ignored) {
                    objective = Double.NaN;
                }
                continue;
            }
            if (line.startsWith("# Columns")) {
                inColumns = true;
                continue;
            }
            if (line.startsWith("# Rows") || line.startsWith("# Dual")) {
                inColumns = false;
                continue;
            }
            if (inColumns && !line.startsWith("#")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 2 && (parts[0].startsWith("X") || parts[0].startsWith("x"))) {
                    try {
                        int idx = Integer.parseInt(parts[0].substring(1));
                        if (idx >= 0 && idx < numVars) {
                            values[idx] = Double.parseDouble(parts[1]);
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore non-indexed columns
                    }
                }
            }
        }

        boolean optimal = "Optimal".equalsIgnoreCase(modelStatus);
        boolean feasible = optimal || "Feasible".equalsIgnoreCase(primalStatus);
        String normalized = optimal ? "OPTIMAL"
                : feasible ? "FEASIBLE"
                : modelStatus.toLowerCase(Locale.ROOT).contains("infeasible") ? "INFEASIBLE"
                : "UNKNOWN";
        return new ParsedSolution(normalized, optimal, feasible, objective, values);
    }

    static Path writeNativeOptionsFile(Path dir, boolean mip, int nodeLimit) throws IOException {
        StringBuilder sb = new StringBuilder(96);
        // 关闭 HiGHS 默认在工作目录创建 HiGHS.log，避免 Windows 文件锁与大小写冲突
        sb.append("output_flag = false\n");
        sb.append("log_to_console = false\n");
        if (mip) {
            sb.append("mip_rel_gap = 0.0\n");
            if (nodeLimit > 0) {
                sb.append("mip_max_nodes = ").append(nodeLimit).append('\n');
            }
        }
        Path optFile = dir.resolve("highs.opt");
        Files.writeString(optFile, sb.toString(), StandardCharsets.UTF_8);
        return optFile;
    }

    static String readTail(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return "";
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return text.length() > 600 ? text.substring(text.length() - 600) : text;
        } catch (IOException ignored) {
            return "";
        }
    }

    static void deleteTempDirWithRetry(Path dir) {
        if (dir == null) {
            return;
        }
        final int maxAttempts = 5;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            if (!Files.exists(dir)) {
                return;
            }
            if (attempt < maxAttempts - 1) {
                if (tryDeleteDirectoryQuietly(dir)) {
                    return;
                }
                try {
                    Thread.sleep(25L * (attempt + 1));
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    return;
                }
            } else {
                IsolatedProcessRunner.deleteTempDirectory(dir);
            }
        }
    }

    private static boolean tryDeleteDirectoryQuietly(Path dir) {
        try (var stream = Files.walk(dir)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
            return !Files.exists(dir);
        } catch (IOException ignored) {
            return false;
        }
    }
}
