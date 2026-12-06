package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.business.model.IntegrationProgress;
import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import com.example.cutdemotwo.contracts.tenant.TenantContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;

/** Single application process, atomic replacement, independent of the inventory file. */
public final class FileIntegrationDeliveryStore implements IntegrationDeliveryStore {
    private final Path directory;
    private final FileStoreSupport.DirectoryLock dirLock;
    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();

    public FileIntegrationDeliveryStore(Path directory) {
        this.directory = directory.toAbsolutePath();
        this.dirLock = FileStoreSupport.DirectoryLock.acquire(
                this.directory, "delivery.lock", "集成回执目录已被另一进程占用", "无法独占集成回执目录"
        );
    }

    private Path resolveDirectory() {
        return FileStoreSupport.resolveTenantDirectory(directory, TenantContext.currentTenantId());
    }

    private Path path(String consumer) {
        if (consumer == null || !consumer.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("无效的集成方编号");
        }
        return resolveDirectory().resolve(consumer + ".json");
    }

    @Override
    public IntegrationProgress read(String consumer) {
        rwLock.readLock().lock();
        try {
            return readLocked(consumer);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    private IntegrationProgress readLocked(String consumer) {
        Path file = path(consumer);
        try {
            return Files.exists(file)
                    ? JsonMapperSupport.DEFAULT.readValue(file.toFile(), IntegrationProgress.class)
                    : IntegrationProgress.empty();
        } catch (RuntimeException error) {
            throw new IllegalStateException("集成回执读取失败，原文件保留", error);
        }
    }

    @Override
    public <T> T update(String consumer, Function<IntegrationProgress, Change<T>> command) {
        rwLock.writeLock().lock();
        try {
            var before = readLocked(consumer);
            var change = command.apply(before);
            if (!before.equals(change.progress())) {
                Path targetDir = resolveDirectory();
                Path target = path(consumer);
                try {
                    byte[] payload = JsonMapperSupport.DEFAULT.writeValueAsBytes(
                            change.progress().withVersion(before.version() + 1)
                    );
                    FileStoreSupport.writeAtomically(targetDir, target, "delivery-", ".tmp", payload, true, false, null);
                } catch (IOException error) {
                    throw new IllegalStateException("集成回执保存失败", error);
                }
            }
            return change.result();
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    @Override
    public long now() {
        return System.currentTimeMillis();
    }

    @Override
    public void close() {
        dirLock.close();
    }
}
