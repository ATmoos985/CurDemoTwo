package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.jobs.StoredOptimizationJob;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.DeserializationFeature;
import java.nio.channels.*;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;

/** One dispatcher owns this directory for its entire lifetime. Documents replace atomically or fail. */
public final class FileOptimizationJobStore implements OptimizationJobStore {
    @FunctionalInterface
    interface AtomicReplace {
        void move(Path source, Path target) throws IOException;
    }
    private final AtomicReplace replace;
    private final Path directory;
    private final FileChannel channel;
    private final FileLock lock;
    private final JsonMapper json = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    public FileOptimizationJobStore(Path directory) {
        this(directory, (source, target) -> Files.move(source, target,
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
    }
    FileOptimizationJobStore(Path directory, AtomicReplace replace) {
        this.replace = replace;
        this.directory = directory.toAbsolutePath();
        FileChannel opened = null;
        try {
            Files.createDirectories(this.directory);
            opened = FileChannel.open(this.directory.resolve("dispatcher.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            var acquired = opened.tryLock();
            if (acquired == null) throw new IllegalStateException("计算作业目录已由另一服务占用");
            channel = opened; lock = acquired;
        } catch (IOException | RuntimeException error) {
            if (opened != null) try { opened.close(); } catch (IOException ignored) {}
            throw new IllegalStateException("无法独占计算作业存储目录", error);
        }
    }
    private Path resolveDirectory(String tenantId) {
        String normalized = TenantContext.normalizeTenantId(tenantId);
        if (TenantContext.DEFAULT_TENANT_ID.equals(normalized)) {
            return directory;
        }
        return directory.resolve("tenants").resolve(normalized);
    }

    @Override public List<StoredOptimizationJob> load() {
        String tenantId = TenantContext.currentTenantId();
        return loadFromDirectory(resolveDirectory(tenantId), tenantId);
    }

    @Override public List<StoredOptimizationJob> loadAllTenants() {
        var result = new ArrayList<StoredOptimizationJob>(loadFromDirectory(directory, TenantContext.DEFAULT_TENANT_ID));
        Path tenantsRoot = directory.resolve("tenants");
        if (Files.isDirectory(tenantsRoot)) {
            try (var dirs = Files.list(tenantsRoot)) {
                for (Path sub : dirs.filter(Files::isDirectory).sorted().toList()) {
                    String tid = TenantContext.normalizeTenantId(sub.getFileName().toString());
                    result.addAll(loadFromDirectory(sub, tid));
                }
            } catch (IOException | RuntimeException error) {
                throw new IllegalStateException("计算作业租户目录扫描失败，原文件保留", error);
            }
        }
        return result;
    }

    private List<StoredOptimizationJob> loadFromDirectory(Path dir, String expectedTenant) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (var files = Files.list(dir)) {
            var result = new ArrayList<StoredOptimizationJob>();
            for (Path path : files.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json")).sorted().toList()) {
                var document = json.readValue(path.toFile(), StoredOptimizationJob.class);
                if (document.job() == null || !path.getFileName().toString().equals(document.job().id() + ".json"))
                    throw new IllegalStateException("作业文件身份不一致");
                if (document.tenantId() == null && !TenantContext.DEFAULT_TENANT_ID.equals(expectedTenant)) {
                    document = new StoredOptimizationJob(document.idempotencyKey(), document.input(), document.job(),
                            document.result(), document.workbenchSource(), expectedTenant);
                } else if (!expectedTenant.equals(document.effectiveTenantId())) {
                    throw new IllegalStateException("作业文件租户身份不一致");
                }
                result.add(document);
            }
            return result;
        } catch (IOException | RuntimeException error) { throw new IllegalStateException("计算作业读取失败，原文件保留", error); }
    }

    @Override public void save(StoredOptimizationJob document) {
        String id = document.job().id();
        if (!id.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("无效的作业标识");
        String targetTenant = document.tenantId() != null
                ? document.effectiveTenantId()
                : TenantContext.currentTenantId();
        StoredOptimizationJob toWrite = (document.tenantId() == null && !TenantContext.DEFAULT_TENANT_ID.equals(targetTenant))
                ? new StoredOptimizationJob(document.idempotencyKey(), document.input(), document.job(),
                        document.result(), document.workbenchSource(), targetTenant)
                : document;
        Path targetDir = resolveDirectory(targetTenant);
        Path temporary = null;
        try {
            Files.createDirectories(targetDir);
            temporary = Files.createTempFile(targetDir, "pending-", ".tmp");
            Files.write(temporary, json.writeValueAsBytes(toWrite));
            try (var output = FileChannel.open(temporary, StandardOpenOption.WRITE)) { output.force(true); }
            replaceSnapshot(temporary, targetDir.resolve(id + ".json"));
        } catch (IOException error) { throw new IllegalStateException("计算作业保存失败", error); }
        finally { if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) {} }
    }
    private void replaceSnapshot(Path source, Path target) throws IOException {
        // Windows can briefly deny replacement while another process has a snapshot open.
        for (int delayMillis = 10; ; delayMillis *= 2) {
            try {
                replace.move(source, target);
                return;
            } catch (AccessDeniedException denied) {
                if (delayMillis > 160) throw denied;
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    denied.addSuppressed(interrupted);
                    throw denied;
                }
            }
        }
    }
    @Override public void delete(String id) {
        if (id == null || !id.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("无效的作业标识");
        try {
            deleteSnapshot(resolveDirectory(TenantContext.currentTenantId()).resolve(id + ".json"));
        } catch (IOException error) {
            throw new IllegalStateException("计算作业删除失败", error);
        }
    }
    private void deleteSnapshot(Path target) throws IOException {
        for (int delayMillis = 10; ; delayMillis *= 2) {
            try {
                Files.deleteIfExists(target);
                return;
            } catch (AccessDeniedException denied) {
                if (delayMillis > 160) throw denied;
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    denied.addSuppressed(interrupted);
                    throw denied;
                }
            }
        }
    }
    @Override public void close() {
        try { lock.release(); channel.close(); }
        catch (IOException error) { throw new IllegalStateException("作业存储关闭失败",error); }
    }
}
