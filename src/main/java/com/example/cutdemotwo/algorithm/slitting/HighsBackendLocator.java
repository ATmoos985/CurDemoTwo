package com.example.cutdemotwo.algorithm.slitting;

import com.example.cutdemotwo.algorithm.runtime.IsolatedProcessRunner;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 原生 {@code highs} 与 Python SciPy(HiGHS) 运行时路径探测辅助类。
 */
final class HighsBackendLocator {
    private HighsBackendLocator() {}

    static Optional<Path> resolvePathIfExecutable(Path path) {
        if (path == null) {
            return Optional.empty();
        }
        Path normalized = path.toAbsolutePath().normalize();
        return isExecutableFile(normalized) ? Optional.of(normalized) : Optional.empty();
    }

    static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }

    static boolean isWindowsOs() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    static Optional<Path> resolveNativeBinary(
            String explicitPath,
            String sysPropPath,
            String envPath,
            Path defaultPath
    ) {
        for (String candidate : new String[]{explicitPath, sysPropPath, envPath}) {
            if (isNonBlank(candidate)) {
                Path p = Path.of(candidate.trim()).toAbsolutePath().normalize();
                if (isExecutableFile(p)) {
                    return Optional.of(p);
                }
            }
        }
        if (defaultPath != null) {
            Path p = defaultPath.toAbsolutePath().normalize();
            if (isExecutableFile(p)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    static boolean isExecutableFile(Path path) {
        try {
            return Files.isRegularFile(path) && Files.isExecutable(path);
        } catch (SecurityException ignored) {
            return false;
        }
    }

    static List<String> buildPythonCandidates(
            String explicitPythonPath,
            String sysPropPath,
            String envPath,
            Path baseDir,
            boolean windowsOs,
            String venvWindowsRel,
            String venvUnixRel
    ) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (isNonBlank(explicitPythonPath)) {
            candidates.add(explicitPythonPath.trim());
            return List.copyOf(candidates);
        }
        if (isNonBlank(sysPropPath)) {
            candidates.add(sysPropPath.trim());
        }
        if (isNonBlank(envPath)) {
            candidates.add(envPath.trim());
        }
        if (baseDir != null) {
            Path normalizedBase = baseDir.toAbsolutePath().normalize();
            String firstRel = windowsOs ? venvWindowsRel : venvUnixRel;
            String secondRel = windowsOs ? venvUnixRel : venvWindowsRel;
            for (String rel : new String[]{firstRel, secondRel}) {
                Path venvPy = normalizedBase.resolve(rel).normalize();
                if (isExecutableFile(venvPy)) {
                    candidates.add(venvPy.toString());
                }
            }
        }
        candidates.add("python");
        candidates.add("python3");
        return List.copyOf(candidates);
    }

    static boolean probePythonSciPy(String pythonCmd, long probeTimeoutMs) {
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    pythonCmd, "-c",
                    "import numpy; from scipy.optimize import linprog, milp; print('HIGHS_SCIPY_OK')"
            );
            pb.redirectErrorStream(true);
            IsolatedProcessRunner.RunResult run = IsolatedProcessRunner.run(pb, probeTimeoutMs, 25L, true);
            return !run.timedOut() && run.exitCode() == 0;
        } catch (Exception ignored) {
            return false;
        }
    }
}
