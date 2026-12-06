package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.tenant.TenantContext;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * {@code persistence} 层文件存储公共辅助：统一租户子目录解析、进程级文件锁、fsync 临时文件落盘与 Windows 退避原子替换。
 */
final class FileStoreSupport {
    private FileStoreSupport() {}

    record DirectoryLock(FileChannel channel, FileLock lock) implements AutoCloseable {
        static DirectoryLock acquire(Path directory, String lockFileName, String busyMessage, String initErrorMessage) {
            FileChannel opened = null;
            try {
                Files.createDirectories(directory);
                opened = FileChannel.open(directory.resolve(lockFileName), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock acquired = opened.tryLock();
                if (acquired == null) {
                    throw new IllegalStateException(busyMessage);
                }
                return new DirectoryLock(opened, acquired);
            } catch (IOException | RuntimeException error) {
                if (opened != null) {
                    try {
                        opened.close();
                    } catch (IOException ignored) {
                    }
                }
                if (error instanceof IllegalStateException ise && busyMessage.equals(ise.getMessage())) {
                    throw ise;
                }
                throw new IllegalStateException(initErrorMessage, error);
            }
        }

        @Override
        public void close() {
            try {
                lock.release();
                channel.close();
            } catch (IOException error) {
                throw new IllegalStateException("关闭存储目录锁失败", error);
            }
        }
    }

    @FunctionalInterface
    interface FileMover {
        void move(Path source, Path target) throws IOException;
    }

    static Path resolveTenantDirectory(Path baseDir, String tenantId) {
        String normalized = TenantContext.normalizeTenantId(tenantId);
        if (TenantContext.DEFAULT_TENANT_ID.equals(normalized)) {
            return baseDir;
        }
        return baseDir.resolve("tenants").resolve(normalized);
    }

    static Path resolveTenantFile(Path baseFile, String tenantId) {
        if (TenantContext.DEFAULT_TENANT_ID.equals(tenantId)) {
            return baseFile;
        }
        Path abs = baseFile.toAbsolutePath();
        Path parent = abs.getParent();
        Path tenantsRoot = parent == null ? Path.of("tenants") : parent.resolve("tenants");
        return tenantsRoot.resolve(tenantId).resolve(abs.getFileName());
    }

    static void writeAtomically(
            Path directory,
            Path target,
            String tempPrefix,
            String tempSuffix,
            byte[] payload,
            boolean fsync,
            boolean retryAccessDenied,
            FileMover customMover
    ) throws IOException {
        Files.createDirectories(directory);
        Path temp = null;
        try {
            temp = Files.createTempFile(directory, tempPrefix, tempSuffix);
            Files.write(temp, payload);
            if (fsync) {
                try (FileChannel out = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                    out.force(true);
                }
            }
            moveAtomically(temp, target, retryAccessDenied, customMover);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    static void moveAtomically(Path source, Path target, boolean retryAccessDenied, FileMover customMover) throws IOException {
        FileMover mover = customMover != null ? customMover : FileStoreSupport::moveReplace;
        if (!retryAccessDenied) {
            mover.move(source, target);
            return;
        }
        for (int delayMillis = 10; ; delayMillis *= 2) {
            try {
                mover.move(source, target);
                return;
            } catch (AccessDeniedException denied) {
                if (delayMillis > 160) {
                    throw denied;
                }
                sleepBackoff(delayMillis, denied);
            }
        }
    }

    static boolean deleteWithRetry(Path target) throws IOException {
        for (int delayMillis = 10; ; delayMillis *= 2) {
            try {
                return Files.deleteIfExists(target);
            } catch (AccessDeniedException denied) {
                if (delayMillis > 160) {
                    throw denied;
                }
                sleepBackoff(delayMillis, denied);
            }
        }
    }

    static List<Path> listJsonFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (var stream = Files.list(dir)) {
            return stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }

    private static void moveReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException | AccessDeniedException | UnsupportedOperationException fallback) {
            if (fallback instanceof AccessDeniedException) {
                throw fallback;
            }
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void sleepBackoff(int delayMillis, AccessDeniedException denied) throws AccessDeniedException {
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            denied.addSuppressed(interrupted);
            throw denied;
        }
    }
}
