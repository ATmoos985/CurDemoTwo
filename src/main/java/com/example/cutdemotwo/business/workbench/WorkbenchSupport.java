package com.example.cutdemotwo.business.workbench;

import com.example.cutdemotwo.business.cutting.ConstraintPackCatalogService;
import com.example.cutdemotwo.contracts.geometry.Defect;
import com.example.cutdemotwo.contracts.jobs.OptimizationFailure;
import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * {@code workbench} 包共享锁映射、摘要工具、缺陷禁入区构建与约束包校验辅助类。
 */
final class WorkbenchSupport {
    private static final SecureRandom RANDOM = new SecureRandom();

    private WorkbenchSupport() {}

    static final class KeyedLockMap {
        private static final class Entry {
            final ReentrantLock lock = new ReentrantLock();
            int refs = 0;
        }

        private final ConcurrentHashMap<String, Entry> locks = new ConcurrentHashMap<>();

        <T> T withLock(String key, Supplier<T> action) {
            Entry entry = locks.compute(key, (k, existing) -> {
                Entry target = existing != null ? existing : new Entry();
                target.refs++;
                return target;
            });
            entry.lock.lock();
            try {
                return action.get();
            } finally {
                entry.lock.unlock();
                releaseEntry(key, entry);
            }
        }

        int tryWithLockImmediate(String key, IntSupplier action) {
            Entry entry = locks.compute(key, (k, existing) -> {
                Entry target = existing != null ? existing : new Entry();
                target.refs++;
                return target;
            });
            boolean acquired = false;
            try {
                if (!entry.lock.isHeldByCurrentThread() && entry.lock.tryLock()) {
                    acquired = true;
                    return action.getAsInt();
                }
                return 0;
            } finally {
                if (acquired) {
                    entry.lock.unlock();
                }
                releaseEntry(key, entry);
            }
        }

        private void releaseEntry(String key, Entry entry) {
            locks.computeIfPresent(key, (k, existing) -> {
                if (existing == entry) {
                    existing.refs--;
                    if (existing.refs <= 0) {
                        return null;
                    }
                }
                return existing;
            });
        }
    }

    static OptimizationFailure failure(String code, String message, int status) {
        return new OptimizationFailure(code, message, status, false);
    }

    static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    static double round1(double value) {
        if (!Double.isFinite(value)) return 0.0;
        double q = Math.rint(value * 10.0) / 10.0;
        return q == 0.0 ? 0.0 : q;
    }

    static String randomHex(int byteCount) {
        byte[] bytes = new byte[byteCount];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    static String sha256Hex(String input) {
        return sha256HexBytes(input.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256HexBytes(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static ConstraintPack resolveConstraintPack(
            ConstraintPackCatalogService packCatalogService,
            String packId,
            ConstraintPack inlinePack
    ) {
        try {
            if (packCatalogService != null) {
                return packCatalogService.resolvePack(packId, inlinePack);
            }
            if (inlinePack != null) {
                ConstraintPack.validatePrimitives(inlinePack);
                return inlinePack;
            }
            if (packId == null || packId.isBlank() || "none".equalsIgnoreCase(packId.trim())) {
                return null;
            }
            String cleanId = packId.trim();
            return ConstraintPackDescriptor.findStandardById(cleanId)
                    .map(ConstraintPackDescriptor::pack)
                    .orElseThrow(() -> new IllegalArgumentException("未找到指定的行业契约包: " + cleanId));
        } catch (RuntimeException invalid) {
            throw failure("INVALID_INPUT", invalid.getMessage(), 400);
        }
    }

    static List<NestingProblem.Exclusion> buildDefectExclusions(
            List<Defect> defects,
            double maxX,
            double maxY,
            double solverMaterialW,
            double solverMaterialH,
            int maxExclusions,
            boolean includePolicy
    ) {
        List<NestingProblem.Exclusion> exclusions = new ArrayList<>();
        if (defects == null) {
            return exclusions;
        }
        for (Defect d : defects) {
            if (d == null) continue;
            double x0 = Math.max(0.0, WorkbenchTaskViewSupport.quantize01(d.getX()));
            double y0 = Math.max(0.0, WorkbenchTaskViewSupport.quantize01(d.getY()));
            double x1 = Math.min(maxX, WorkbenchTaskViewSupport.quantize01(d.getX() + d.getW()));
            double y1 = Math.min(maxY, WorkbenchTaskViewSupport.quantize01(d.getY() + d.getH()));
            double ew = WorkbenchTaskViewSupport.quantize01(x1 - x0);
            double eh = WorkbenchTaskViewSupport.quantize01(y1 - y0);
            if (ew >= 0.1 && eh >= 0.1 && x0 < solverMaterialW && y0 < solverMaterialH) {
                if (maxExclusions > 0 && exclusions.size() >= maxExclusions) break;
                exclusions.add(includePolicy
                        ? new NestingProblem.Exclusion(
                                exclusions.size() + 1, x0, y0, NestingProblem.Shape.rectangle(ew, eh),
                                0.0, d.getSeverity(), d.getAvoidanceStrategy())
                        : new NestingProblem.Exclusion(
                                exclusions.size() + 1, x0, y0, NestingProblem.Shape.rectangle(ew, eh), 0.0));
            }
        }
        return exclusions;
    }
}
