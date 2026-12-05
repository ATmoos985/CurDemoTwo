package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.tenant.TenantContext;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ConcurrentHashMap;

/** Local single-process storage. The MySQL store provides cross-process concurrency control. */
public class FileInventoryStore implements InventoryStore {
    private record FileRevisionCache(long revision, long lastModified, long size) {}

    private final Path file;
    private final ObjectMapper json = new ObjectMapper();
    private final ConcurrentHashMap<String, FileRevisionCache> revisionCaches = new ConcurrentHashMap<>();

    public FileInventoryStore(String path) { file = Path.of(path); }

    private Path resolveFile(String tenantId) {
        if (TenantContext.DEFAULT_TENANT_ID.equals(tenantId)) {
            return file;
        }
        Path abs = file.toAbsolutePath();
        Path parent = abs.getParent();
        Path fileName = abs.getFileName();
        Path tenantsRoot = parent == null ? Path.of("tenants") : parent.resolve("tenants");
        return tenantsRoot.resolve(tenantId).resolve(fileName);
    }

    @Override public Long currentRevision() {
        String tenantId = TenantContext.currentTenantId();
        Path target = resolveFile(tenantId);
        if (!Files.exists(target)) {
            revisionCaches.put(tenantId, new FileRevisionCache(0L, Long.MIN_VALUE, -1L));
            return 0L;
        }
        try {
            long mtime = Files.getLastModifiedTime(target).toMillis();
            long size = Files.size(target);
            FileRevisionCache cached = revisionCaches.get(tenantId);
            if (cached != null && mtime == cached.lastModified() && size == cached.size()) {
                return cached.revision();
            }
            var document = json.readTree(target.toFile());
            long rev = document != null && document.has("revision") ? document.get("revision").asLong(0L) : 0L;
            revisionCaches.put(tenantId, new FileRevisionCache(rev, mtime, size));
            return rev;
        } catch (Exception e) {
            throw new IllegalStateException("库存文件版本探测失败，请检查后恢复: " + target, e);
        }
    }

    @Override public String healthCheckError() {
        try {
            String tenantId = TenantContext.currentTenantId();
            Path abs = resolveFile(tenantId).toAbsolutePath();
            if (Files.exists(abs)) {
                if (!Files.isRegularFile(abs) || !Files.isReadable(abs)) {
                    return "库存文件不可读: " + abs;
                }
            } else {
                Path parent = abs.getParent();
                while (parent != null && !Files.exists(parent)) {
                    parent = parent.getParent();
                }
                if (parent != null && !Files.isDirectory(parent)) {
                    return "库存父路径不是有效目录: " + parent;
                }
            }
            return null;
        } catch (Exception e) {
            return "文件存储检查失败: " + e.getMessage();
        }
    }

    @Override public InventorySnapshot load() {
        String tenantId = TenantContext.currentTenantId();
        Path target = resolveFile(tenantId);
        if (!Files.exists(target)) return null;
        try {
            long mtime = Files.getLastModifiedTime(target).toMillis();
            long size = Files.size(target);
            var document = (tools.jackson.databind.node.ObjectNode) json.readTree(target.toFile());
            if (!document.has("revision")) document.put("revision", 0L);
            InventorySnapshot snapshot = json.treeToValue(document, InventorySnapshot.class);
            revisionCaches.put(tenantId, new FileRevisionCache(snapshot.revision(), mtime, size));
            return snapshot;
        } catch (Exception e) {
            throw new IllegalStateException("库存文件读取失败，请检查后恢复: " + target, e);
        }
    }

    @Override public long save(InventorySnapshot snapshot) {
        String tenantId = TenantContext.currentTenantId();
        Path target = resolveFile(tenantId);
        var previous = load();
        com.example.cutdemotwo.business.model.InventoryLedgerEntry.requireAppendOnly(
                previous == null ? java.util.List.of() : previous.ledger(), snapshot.ledger());
        com.example.cutdemotwo.business.model.InventoryTransfer.requireAppendOnly(
                previous == null ? java.util.Map.of() : previous.transfers(), snapshot.transfers());
        com.example.cutdemotwo.business.model.InventoryEvent.requireAppendOnly(
                previous == null ? java.util.List.of() : previous.outbox(), snapshot.outbox());
        com.example.cutdemotwo.business.model.InventoryCount.requireAppendOnly(
                previous == null ? java.util.Map.of() : previous.counts(), snapshot.counts());
        com.example.cutdemotwo.business.model.QualityReleaseDocument.requireAppendOnly(
                previous == null ? java.util.Map.of() : previous.qualityReleases(), snapshot.qualityReleases());
        com.example.cutdemotwo.business.model.InventoryReceiptDocument.requireAppendOnly(
                previous == null ? java.util.Map.of() : previous.inventoryReceipts(), snapshot.inventoryReceipts());
        com.example.cutdemotwo.business.model.MaterialIssueDocument.requireAppendOnly(
                previous == null ? java.util.Map.of() : previous.materialIssues(), snapshot.materialIssues());
        com.example.cutdemotwo.business.model.InventoryBatchImportDocument.requireAppendOnly(
                previous == null ? java.util.Map.of() : previous.batchImports(), snapshot.batchImports());
        try {
            Path parent = target.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            Path temporary = Files.createTempFile(parent, "cutdemo-", ".json");
            long nextRevision = snapshot.revision() + 1;
            try {
                json.writeValue(temporary.toFile(), snapshot.withRevision(nextRevision));
                try { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
                catch (AtomicMoveNotSupportedException e) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
            } finally { Files.deleteIfExists(temporary); }
            revisionCaches.put(tenantId, new FileRevisionCache(
                    nextRevision, Files.getLastModifiedTime(target).toMillis(), Files.size(target)));
            return nextRevision;
        } catch (IOException e) { throw new IllegalStateException("库存保存失败: " + target, e); }
    }
}
