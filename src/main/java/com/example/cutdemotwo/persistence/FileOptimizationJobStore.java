package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import com.example.cutdemotwo.contracts.jobs.StoredOptimizationJob;
import com.example.cutdemotwo.contracts.tenant.TenantContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** One dispatcher owns this directory for its entire lifetime. Documents replace atomically or fail. */
public final class FileOptimizationJobStore implements OptimizationJobStore {
    @FunctionalInterface
    interface AtomicReplace {
        void move(Path source, Path target) throws IOException;
    }

    private final FileStoreSupport.FileMover replace;
    private final Path directory;
    private final FileStoreSupport.DirectoryLock dirLock;

    public FileOptimizationJobStore(Path directory) {
        this(directory, (source, target) -> Files.move(source, target,
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
    }

    FileOptimizationJobStore(Path directory, AtomicReplace replace) {
        this.replace = replace::move;
        this.directory = directory.toAbsolutePath();
        this.dirLock = FileStoreSupport.DirectoryLock.acquire(
                this.directory, "dispatcher.lock", "计算作业目录已由另一服务占用", "无法独占计算作业存储目录"
        );
    }

    private Path resolveDirectory(String tenantId) {
        return FileStoreSupport.resolveTenantDirectory(directory, tenantId);
    }

    @Override
    public List<StoredOptimizationJob> load() {
        String tenantId = TenantContext.currentTenantId();
        return loadFromDirectory(resolveDirectory(tenantId), tenantId);
    }

    @Override
    public List<StoredOptimizationJob> loadAllTenants() {
        var result = new ArrayList<>(loadFromDirectory(directory, TenantContext.DEFAULT_TENANT_ID));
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
        try {
            List<Path> files = FileStoreSupport.listJsonFiles(dir);
            var result = new ArrayList<StoredOptimizationJob>(files.size());
            for (Path path : files) {
                var document = JsonMapperSupport.STRICT_PERSISTENCE.readValue(path.toFile(), StoredOptimizationJob.class);
                if (document.job() == null || !path.getFileName().toString().equals(document.job().id() + ".json")) {
                    throw new IllegalStateException("作业文件身份不一致");
                }
                if (document.tenantId() == null && !TenantContext.DEFAULT_TENANT_ID.equals(expectedTenant)) {
                    document = new StoredOptimizationJob(document.idempotencyKey(), document.input(), document.job(),
                            document.result(), document.workbenchSource(), expectedTenant);
                } else if (!expectedTenant.equals(document.effectiveTenantId())) {
                    throw new IllegalStateException("作业文件租户身份不一致");
                }
                result.add(document);
            }
            return result;
        } catch (IOException | RuntimeException error) {
            throw new IllegalStateException("计算作业读取失败，原文件保留", error);
        }
    }

    @Override
    public void save(StoredOptimizationJob document) {
        String id = document.job().id();
        if (!id.matches("[0-9a-f-]{36}")) {
            throw new IllegalArgumentException("无效的作业标识");
        }
        String targetTenant = document.tenantId() != null
                ? document.effectiveTenantId()
                : TenantContext.currentTenantId();
        StoredOptimizationJob toWrite = (document.tenantId() == null && !TenantContext.DEFAULT_TENANT_ID.equals(targetTenant))
                ? new StoredOptimizationJob(document.idempotencyKey(), document.input(), document.job(),
                        document.result(), document.workbenchSource(), targetTenant)
                : document;
        Path targetDir = resolveDirectory(targetTenant);
        try {
            FileStoreSupport.writeAtomically(
                    targetDir, targetDir.resolve(id + ".json"), "pending-", ".tmp",
                    JsonMapperSupport.STRICT_PERSISTENCE.writeValueAsBytes(toWrite),
                    true, true, replace
            );
        } catch (IOException error) {
            throw new IllegalStateException("计算作业保存失败", error);
        }
    }

    @Override
    public void delete(String id) {
        if (id == null || !id.matches("[0-9a-f-]{36}")) {
            throw new IllegalArgumentException("无效的作业标识");
        }
        try {
            FileStoreSupport.deleteWithRetry(resolveDirectory(TenantContext.currentTenantId()).resolve(id + ".json"));
        } catch (IOException error) {
            throw new IllegalStateException("计算作业删除失败", error);
        }
    }

    @Override
    public void close() {
        dirLock.close();
    }
}
