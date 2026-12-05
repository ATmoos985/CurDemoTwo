package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Stream;

/**
 * 文件模式企业自定义契约包持久化存储：
 * 独立写入 {@code *.constraint-packs} 目录，采用读写锁 + 临时文件落盘 + 原子替换，绝不触碰实物库存状态文件。
 */
public final class FileConstraintPackStore implements ConstraintPackStore {
    public static final String VALID_PACK_ID_PATTERN = "[a-z0-9][a-z0-9_-]{1,63}";

    private final Path directory;
    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private record StoredCustomPack(
            ConstraintPackDescriptor descriptor,
            String createdBy,
            long createdAt,
            String updatedBy,
            long updatedAt
    ) {}

    public FileConstraintPackStore(Path directory) {
        this.directory = Objects.requireNonNull(directory, "契约包存储目录不能为空").toAbsolutePath();
        try {
            Files.createDirectories(this.directory);
        } catch (IOException error) {
            throw new IllegalStateException("无法初始化自定义契约包存储目录: " + this.directory, error);
        }
    }

    private Path resolveDirectory() {
        String tenantId = TenantContext.currentTenantId();
        if (TenantContext.DEFAULT_TENANT_ID.equals(tenantId)) {
            return directory;
        }
        return directory.resolve("tenants").resolve(tenantId);
    }

    @Override
    public List<ConstraintPackDescriptor> listAll() {
        Path activeDir = resolveDirectory();
        rwLock.readLock().lock();
        try {
            if (!Files.isDirectory(activeDir)) {
                return List.of();
            }
            List<StoredCustomPack> records = new ArrayList<>();
            try (Stream<Path> stream = Files.list(activeDir)) {
                List<Path> files = stream
                        .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                        .toList();
                for (Path file : files) {
                    StoredCustomPack stored = readRecord(file);
                    if (stored != null && stored.descriptor() != null) {
                        records.add(stored);
                    }
                }
            } catch (IOException error) {
                throw new IllegalStateException("读取自定义契约包目录失败", error);
            }
            records.sort(Comparator.comparingLong(StoredCustomPack::updatedAt).reversed()
                    .thenComparing(r -> r.descriptor().packId()));
            List<ConstraintPackDescriptor> out = new ArrayList<>(records.size());
            for (StoredCustomPack rec : records) {
                out.add(asCustom(rec.descriptor()));
            }
            return List.copyOf(out);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    @Override
    public Optional<ConstraintPackDescriptor> find(String packId) {
        if (packId == null || !packId.matches(VALID_PACK_ID_PATTERN)) {
            return Optional.empty();
        }
        Path activeDir = resolveDirectory();
        rwLock.readLock().lock();
        try {
            Path file = activeDir.resolve(packId + ".json");
            if (!Files.exists(file)) {
                return Optional.empty();
            }
            StoredCustomPack stored = readRecord(file);
            return stored == null || stored.descriptor() == null
                    ? Optional.empty()
                    : Optional.of(asCustom(stored.descriptor()));
        } finally {
            rwLock.readLock().unlock();
        }
    }

    @Override
    public ConstraintPackDescriptor save(ConstraintPackDescriptor descriptor, String actor) {
        Objects.requireNonNull(descriptor, "descriptor");
        String packId = descriptor.packId();
        if (packId == null || !packId.matches(VALID_PACK_ID_PATTERN)) {
            throw new IllegalArgumentException("自定义契约包标识不合法（仅允许 2–64 位小写字母、数字、连字符或下划线）");
        }
        ConstraintPackDescriptor normalized = asCustom(descriptor);
        String cleanActor = (actor == null || actor.isBlank()) ? "LOCAL" : actor.trim();
        long now = System.currentTimeMillis();

        Path activeDir = resolveDirectory();
        rwLock.writeLock().lock();
        try {
            Files.createDirectories(activeDir);
            Path target = activeDir.resolve(packId + ".json");
            StoredCustomPack existing = Files.exists(target) ? readRecord(target) : null;
            StoredCustomPack next = new StoredCustomPack(
                    normalized,
                    existing != null ? existing.createdBy() : cleanActor,
                    existing != null ? existing.createdAt() : now,
                    cleanActor,
                    now
            );
            Path temp = null;
            try {
                temp = Files.createTempFile(activeDir, "pack-", ".tmp");
                Files.write(temp, json.writeValueAsBytes(next));
                try (FileChannel out = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                    out.force(true);
                }
                replaceAtomically(temp, target);
            } finally {
                if (temp != null) {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (IOException ignored) {
                    }
                }
            }
            return normalized;
        } catch (IOException error) {
            throw new IllegalStateException("写入自定义契约包失败: " + packId, error);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    @Override
    public boolean delete(String packId) {
        if (packId == null || !packId.matches(VALID_PACK_ID_PATTERN)) {
            return false;
        }
        Path activeDir = resolveDirectory();
        rwLock.writeLock().lock();
        try {
            Path target = activeDir.resolve(packId + ".json");
            return Files.deleteIfExists(target);
        } catch (IOException error) {
            throw new IllegalStateException("删除自定义契约包失败: " + packId, error);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private StoredCustomPack readRecord(Path file) {
        try {
            return json.readValue(file.toFile(), StoredCustomPack.class);
        } catch (RuntimeException error) {
            throw new IllegalStateException("解析自定义契约包文件失败: " + file.getFileName(), error);
        }
    }

    private static ConstraintPackDescriptor asCustom(ConstraintPackDescriptor d) {
        return new ConstraintPackDescriptor(
                d.packId(), d.name(), d.description(), d.supportedModes(), d.pack(), Boolean.FALSE
        );
    }

    private static void replaceAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AccessDeniedException | UnsupportedOperationException error) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
