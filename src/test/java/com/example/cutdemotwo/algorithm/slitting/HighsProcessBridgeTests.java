package com.example.cutdemotwo.algorithm.slitting;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link HighsProcessBridge} 后端探测优先级、模式切换、{@code .venv-solver} 校准环境发现及原生日志防锁单元测试（零 Spring 依赖）。
 */
class HighsProcessBridgeTests {

    @Test
    void backendModeParsingAndResolution() {
        assertEquals(HighsProcessBridge.BackendMode.AUTO, HighsProcessBridge.BackendMode.parse(null));
        assertEquals(HighsProcessBridge.BackendMode.AUTO, HighsProcessBridge.BackendMode.parse("   "));
        assertEquals(HighsProcessBridge.BackendMode.AUTO, HighsProcessBridge.BackendMode.parse("AUTO"));
        assertEquals(HighsProcessBridge.BackendMode.SCIPY, HighsProcessBridge.BackendMode.parse("scipy"));
        assertEquals(HighsProcessBridge.BackendMode.SCIPY, HighsProcessBridge.BackendMode.parse("highs-scipy"));
        assertEquals(HighsProcessBridge.BackendMode.NATIVE, HighsProcessBridge.BackendMode.parse("native"));
        assertEquals(HighsProcessBridge.BackendMode.NATIVE, HighsProcessBridge.BackendMode.parse("HIGHS-NATIVE"));
        assertEquals(HighsProcessBridge.BackendMode.AUTO, HighsProcessBridge.BackendMode.parse("unknown-value"));

        assertEquals(HighsProcessBridge.BackendMode.SCIPY,
                HighsProcessBridge.resolveBackendMode("scipy", "native"));
        assertEquals(HighsProcessBridge.BackendMode.NATIVE,
                HighsProcessBridge.resolveBackendMode(" ", "native"));
        assertEquals(HighsProcessBridge.BackendMode.AUTO,
                HighsProcessBridge.resolveBackendMode(null, null));
    }

    @Test
    void pythonCandidatesPrioritizeExplicitThenConfigThenVenvThenSystem(@TempDir Path tempDir) throws Exception {
        Path winVenvPy = createExecutable(tempDir.resolve(HighsProcessBridge.VENV_WINDOWS_PYTHON_REL));
        Path unixVenvPy = createExecutable(tempDir.resolve(HighsProcessBridge.VENV_UNIX_PYTHON_REL));

        // 1. 构造器显式路径严格独占
        List<String> explicitOnly = HighsProcessBridge.buildPythonCandidates(
                "/custom/python", "/prop/python", "/env/python", tempDir, true);
        assertEquals(List.of("/custom/python"), explicitOnly);

        // 2. Windows 顺序：sysProp -> env -> .venv-solver/Scripts/python.exe -> .venv-solver/bin/python -> python -> python3
        List<String> winOrder = HighsProcessBridge.buildPythonCandidates(
                null, "/prop/python", "/env/python", tempDir, true);
        assertEquals(List.of(
                "/prop/python",
                "/env/python",
                winVenvPy.toString(),
                unixVenvPy.toString(),
                "python",
                "python3"
        ), winOrder);

        // 3. Unix 顺序：sysProp -> env -> .venv-solver/bin/python -> .venv-solver/Scripts/python.exe -> python -> python3
        List<String> unixOrder = HighsProcessBridge.buildPythonCandidates(
                null, null, "/env/python", tempDir, false);
        assertEquals(List.of(
                "/env/python",
                unixVenvPy.toString(),
                winVenvPy.toString(),
                "python",
                "python3"
        ), unixOrder);

        // 4. 空目录无 .venv-solver 时不注入不存在路径
        Path emptyDir = Files.createDirectory(tempDir.resolve("empty"));
        List<String> fallbackOrder = HighsProcessBridge.buildPythonCandidates(
                null, null, null, emptyDir, true);
        assertEquals(List.of("python", "python3"), fallbackOrder);
    }

    @Test
    void autoModePrefersWarmSciPyAndDiscoversProjectVenvWhenPresent() {
        withCleanHighsProperties(() -> {
            boolean hasUnixProd = Files.isRegularFile(Path.of(HighsProcessBridge.DEFAULT_UNIX_HIGHS_PATH))
                    && Files.isExecutable(Path.of(HighsProcessBridge.DEFAULT_UNIX_HIGHS_PATH));
            String envHighsPath = System.getenv(HighsProcessBridge.ENV_HIGHS_PATH);
            String envBackend = System.getenv(HighsProcessBridge.ENV_HIGHS_BACKEND);
            if (hasUnixProd || (envHighsPath != null && !envHighsPath.isBlank())
                    || (envBackend != null && !envBackend.isBlank())) {
                return;
            }
            try (HighsProcessBridge bridge = new HighsProcessBridge()) {
                Optional<String> py = bridge.resolvePythonExecutable();
                if (py.isPresent()) {
                    assertEquals(HighsProcessBridge.Backend.SCIPY_HIGHS, bridge.detectBackend(),
                            "auto 模式下温热 SciPy 可用时必须优先命中 highs-scipy，不得被 data/solver/highs.exe 抢占");
                    Path repoVenvWin = Path.of(HighsProcessBridge.VENV_WINDOWS_PYTHON_REL).toAbsolutePath().normalize();
                    Path repoVenvUnix = Path.of(HighsProcessBridge.VENV_UNIX_PYTHON_REL).toAbsolutePath().normalize();
                    if (Files.isRegularFile(repoVenvWin)) {
                        assertEquals(repoVenvWin.toString(), py.get(),
                                "存在 .venv-solver 时应优先命中校准虚拟环境");
                    } else if (Files.isRegularFile(repoVenvUnix)) {
                        assertEquals(repoVenvUnix.toString(), py.get(),
                                "存在 .venv-solver 时应优先命中校准虚拟环境");
                    }
                }
            }
        });
    }

    @Test
    void invalidHighsPathSystemPropertyDoesNotFallThroughToLocalDataSolver(@TempDir Path tempDir) throws Exception {
        createExecutable(tempDir.resolve(HighsProcessBridge.DEFAULT_LOCAL_HIGHS_EXE_PATH));
        Path missing = tempDir.resolve("definitely-missing-highs");

        withSystemProperties(
                HighsProcessBridge.PROP_HIGHS_BACKEND, "auto",
                HighsProcessBridge.PROP_HIGHS_PATH, missing.toString(),
                () -> {
                    try (HighsProcessBridge noPy = new HighsProcessBridge(
                            null, null, false, HighsProcessBridge.BackendMode.AUTO, tempDir)) {
                        assertTrue(noPy.resolveNativeBinary().isEmpty(),
                                "显式配置无效 cutdemo.slitting.highs-path 时绝不能穿透扫到 data/solver/highs.exe");
                        assertEquals(HighsProcessBridge.Backend.UNAVAILABLE, noPy.detectBackend());
                    }
                    try (HighsProcessBridge withPy = new HighsProcessBridge(
                            null, null, true, HighsProcessBridge.BackendMode.AUTO, tempDir)) {
                        assertTrue(withPy.resolveNativeBinary().isEmpty());
                        if (withPy.resolvePythonExecutable().isPresent()) {
                            assertEquals(HighsProcessBridge.Backend.SCIPY_HIGHS, withPy.detectBackend());
                        }
                    }
                }
        );
    }

    @Test
    void backendModeSwitchingAndAutoLocalNativeFallback(@TempDir Path tempDir) throws Exception {
        Path fakeLocalHighs = createExecutable(tempDir.resolve(HighsProcessBridge.DEFAULT_LOCAL_HIGHS_EXE_PATH));
        Path emptyProject = Files.createDirectory(tempDir.resolve("empty-project"));

        withCleanHighsProperties(() -> {
            // 1. NATIVE 模式：命中本地 data/solver/highs.exe；空目录（无原生）严格 UNAVAILABLE 不回退 Python
            try (HighsProcessBridge nativeHit = new HighsProcessBridge(
                    null, null, true, HighsProcessBridge.BackendMode.NATIVE, tempDir)) {
                assertEquals(HighsProcessBridge.Backend.NATIVE_HIGHS, nativeHit.detectBackend());
                assertEquals(Optional.of(fakeLocalHighs), nativeHit.resolveNativeBinary());
            }
            if (!Files.isExecutable(Path.of(HighsProcessBridge.DEFAULT_UNIX_HIGHS_PATH))
                    && !Files.isExecutable(Path.of("/opt/homebrew/bin/highs"))
                    && !Files.isExecutable(Path.of("/usr/local/bin/highs"))) {
                try (HighsProcessBridge nativeMissing = new HighsProcessBridge(
                        null, null, true, HighsProcessBridge.BackendMode.NATIVE, emptyProject)) {
                    assertEquals(HighsProcessBridge.Backend.UNAVAILABLE, nativeMissing.detectBackend(),
                            "native 模式下无原生二进制时必须返回 UNAVAILABLE，不静默回退 Python");
                }
            }

            // 2. SCIPY 模式：跳过本地 data/solver/highs.exe
            try (HighsProcessBridge scipyNoPy = new HighsProcessBridge(
                    null, null, false, HighsProcessBridge.BackendMode.SCIPY, tempDir)) {
                assertTrue(scipyNoPy.resolveNativeBinary().isEmpty());
                assertEquals(HighsProcessBridge.Backend.UNAVAILABLE, scipyNoPy.detectBackend());
            }
            try (HighsProcessBridge scipyWithPy = new HighsProcessBridge(
                    null, null, true, HighsProcessBridge.BackendMode.SCIPY, tempDir)) {
                assertTrue(scipyWithPy.resolveNativeBinary().isEmpty());
                if (scipyWithPy.resolvePythonExecutable().isPresent()) {
                    assertEquals(HighsProcessBridge.Backend.SCIPY_HIGHS, scipyWithPy.detectBackend());
                }
            }

            // 3. AUTO 模式：当无 Python 可用时，正确兜底本地 data/solver/highs.exe
            try (HighsProcessBridge autoFallbackNative = new HighsProcessBridge(
                    null, null, false, HighsProcessBridge.BackendMode.AUTO, tempDir)) {
                assertEquals(HighsProcessBridge.Backend.NATIVE_HIGHS, autoFallbackNative.detectBackend());
                assertEquals(Optional.of(fakeLocalHighs), autoFallbackNative.resolveNativeBinary());
            }
        });

        // 4. 通过 JVM 系统属性 -Dcutdemo.slitting.highs-backend 切换模式
        withSystemProperties(
                HighsProcessBridge.PROP_HIGHS_BACKEND, "native",
                HighsProcessBridge.PROP_HIGHS_PATH, fakeLocalHighs.toString(),
                () -> {
                    try (HighsProcessBridge propNative = new HighsProcessBridge()) {
                        assertEquals(HighsProcessBridge.BackendMode.NATIVE, propNative.effectiveBackendMode());
                        assertEquals(HighsProcessBridge.Backend.NATIVE_HIGHS, propNative.detectBackend());
                        assertEquals(Optional.of(fakeLocalHighs), propNative.resolveNativeBinary());
                    }
                }
        );
        withSystemProperties(
                HighsProcessBridge.PROP_HIGHS_BACKEND, "scipy",
                HighsProcessBridge.PROP_HIGHS_PATH, fakeLocalHighs.toString(),
                () -> {
                    try (HighsProcessBridge propScipy = new HighsProcessBridge()) {
                        assertEquals(HighsProcessBridge.BackendMode.SCIPY, propScipy.effectiveBackendMode());
                        assertTrue(propScipy.resolveNativeBinary().isEmpty());
                        if (propScipy.resolvePythonExecutable().isPresent()) {
                            assertEquals(HighsProcessBridge.Backend.SCIPY_HIGHS, propScipy.detectBackend());
                        }
                    }
                }
        );
    }

    @Test
    void explicitConstructorPathPreservesStrictContract(@TempDir Path tempDir) throws Exception {
        Path fakeBin = createExecutable(tempDir.resolve("custom-highs.exe"));
        Path missing = tempDir.resolve("no-such-highs.exe");

        try (HighsProcessBridge validExplicit = new HighsProcessBridge(fakeBin.toString(), null, true)) {
            assertEquals(HighsProcessBridge.Backend.NATIVE_HIGHS, validExplicit.detectBackend());
            assertEquals(Optional.of(fakeBin), validExplicit.resolveNativeBinary());
        }
        try (HighsProcessBridge missingNoPy = new HighsProcessBridge(missing.toString(), null, false)) {
            assertTrue(missingNoPy.resolveNativeBinary().isEmpty());
            assertEquals(HighsProcessBridge.Backend.UNAVAILABLE, missingNoPy.detectBackend());
        }
        try (HighsProcessBridge missingWithPy = new HighsProcessBridge(missing.toString(), null, true)) {
            assertTrue(missingWithPy.resolveNativeBinary().isEmpty());
            if (missingWithPy.resolvePythonExecutable().isPresent()) {
                assertEquals(HighsProcessBridge.Backend.SCIPY_HIGHS, missingWithPy.detectBackend());
            }
        }
    }

    @Test
    void nativeOptionsFileDisablesHighsLogForBothLpAndMip(@TempDir Path tempDir) throws Exception {
        Path lpDir = Files.createDirectory(tempDir.resolve("lp"));
        Path lpOpt = HighsProcessBridge.writeNativeOptionsFile(lpDir, false, 0);
        String lpText = Files.readString(lpOpt, StandardCharsets.UTF_8);
        assertTrue(lpText.contains("output_flag = false"));
        assertTrue(lpText.contains("log_to_console = false"));
        assertFalse(lpText.contains("mip_rel_gap"));

        Path mipDir = Files.createDirectory(tempDir.resolve("mip"));
        Path mipOpt = HighsProcessBridge.writeNativeOptionsFile(mipDir, true, 16);
        String mipText = Files.readString(mipOpt, StandardCharsets.UTF_8);
        assertTrue(mipText.contains("output_flag = false"));
        assertTrue(mipText.contains("log_to_console = false"));
        assertTrue(mipText.contains("mip_rel_gap = 0.0"));
        assertTrue(mipText.contains("mip_max_nodes = 16"));
    }

    @Test
    void nativeEndToEndSolveSucceedsWithoutLogLockWhenLocalBinaryPresent() {
        Path localExe = Path.of(HighsProcessBridge.DEFAULT_LOCAL_HIGHS_EXE_PATH).toAbsolutePath().normalize();
        Path localUnix = Path.of(HighsProcessBridge.DEFAULT_LOCAL_HIGHS_PATH).toAbsolutePath().normalize();
        Path binary = Files.isRegularFile(localExe) && Files.isExecutable(localExe) ? localExe
                : (Files.isRegularFile(localUnix) && Files.isExecutable(localUnix) ? localUnix : null);
        if (binary == null) {
            return;
        }
        try (HighsProcessBridge nativeBridge = new HighsProcessBridge(binary.toString(), null, false)) {
            assertEquals(HighsProcessBridge.Backend.NATIVE_HIGHS, nativeBridge.detectBackend());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            HighsProcessBridge.GenericSolveRequest mipReq = new HighsProcessBridge.GenericSolveRequest(
                    true, 1, 1,
                    new double[]{1.0},
                    new double[]{0.0},
                    new double[]{Double.POSITIVE_INFINITY},
                    new boolean[]{true},
                    new HighsProcessBridge.MpsSense[]{HighsProcessBridge.MpsSense.GE},
                    new double[]{1.5},
                    new int[]{0, 1},
                    new int[]{0},
                    new double[]{1.0},
                    10,
                    5.0
            );
            for (int i = 0; i < 3; i++) {
                HighsProcessBridge.NativeSolution sol = nativeBridge.solveGeneric(mipReq, deadline);
                assertTrue(sol.optimal(), "Native MIP 求解应返回 OPTIMAL");
                assertEquals(2.0, sol.objective(), 1e-6);
                assertEquals(2.0, sol.values()[0], 1e-6);
            }
        }
    }

    private static Path createExecutable(Path path) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, "#!/bin/sh\n", StandardCharsets.UTF_8);
        path.toFile().setExecutable(true);
        return path.toAbsolutePath().normalize();
    }

    private static void withCleanHighsProperties(Runnable action) {
        String prevBackend = System.getProperty(HighsProcessBridge.PROP_HIGHS_BACKEND);
        String prevHighsPath = System.getProperty(HighsProcessBridge.PROP_HIGHS_PATH);
        String prevPythonPath = System.getProperty(HighsProcessBridge.PROP_PYTHON_PATH);
        try {
            System.clearProperty(HighsProcessBridge.PROP_HIGHS_BACKEND);
            System.clearProperty(HighsProcessBridge.PROP_HIGHS_PATH);
            System.clearProperty(HighsProcessBridge.PROP_PYTHON_PATH);
            action.run();
        } finally {
            restoreProperty(HighsProcessBridge.PROP_HIGHS_BACKEND, prevBackend);
            restoreProperty(HighsProcessBridge.PROP_HIGHS_PATH, prevHighsPath);
            restoreProperty(HighsProcessBridge.PROP_PYTHON_PATH, prevPythonPath);
        }
    }

    private static void withSystemProperties(String k1, String v1, String k2, String v2, Runnable action) {
        String prev1 = System.getProperty(k1);
        String prev2 = System.getProperty(k2);
        try {
            if (v1 == null) System.clearProperty(k1); else System.setProperty(k1, v1);
            if (v2 == null) System.clearProperty(k2); else System.setProperty(k2, v2);
            action.run();
        } finally {
            restoreProperty(k1, prev1);
            restoreProperty(k2, prev2);
        }
    }

    private static void restoreProperty(String key, String previousValue) {
        if (previousValue == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previousValue);
        }
    }
}
