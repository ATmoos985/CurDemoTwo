package com.example.cutdemotwo.config;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code config} 层共享只读 Jackson {@link JsonMapper} 单例、序列化与原子落盘辅助工具（保持 {@code config} 包边界零外泄）。
 */
final class ConfigJson {
    private ConfigJson() {}

    static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    static final JsonMapper PRETTY_MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};

    record PersistUnit(Path target, Object payload) {
        static PersistUnit of(Path target, Object payload) {
            return new PersistUnit(target, payload);
        }
    }

    static String writeList(List<String> values) {
        return MAPPER.writeValueAsString(values == null ? List.of() : values);
    }

    static List<String> readList(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        List<String> parsed = MAPPER.readValue(rawJson, STRING_LIST_TYPE);
        return parsed == null ? List.of() : parsed;
    }

    static List<String> readNullableList(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        List<String> parsed = MAPPER.readValue(rawJson, STRING_LIST_TYPE);
        return parsed == null ? List.of() : parsed;
    }

    static void writeAtomicallyPretty(Path directory, Path target, Object payload) {
        try {
            writeAtomicallyBytes(directory, target, PRETTY_MAPPER.writeValueAsBytes(payload));
        } catch (IOException error) {
            throw new UncheckedIOException("写入本地安全凭据文件失败：" + target, error);
        }
    }

    static void persistBatch(Path directory, PersistUnit... units) {
        List<Path> stagedTemps = new ArrayList<>(units.length);
        List<Path> targets = new ArrayList<>(units.length);
        List<byte[]> backups = new ArrayList<>(units.length);
        List<Boolean> existedBefore = new ArrayList<>(units.length);
        int committedCount = 0;
        try {
            Files.createDirectories(directory);
            for (PersistUnit unit : units) {
                Path tmp = Files.createTempFile(directory, unit.target().getFileName().toString(), ".tmp");
                stagedTemps.add(tmp);
                Files.write(tmp, PRETTY_MAPPER.writeValueAsBytes(unit.payload()));
                boolean exists = Files.isRegularFile(unit.target());
                existedBefore.add(exists);
                backups.add(exists ? Files.readAllBytes(unit.target()) : null);
                targets.add(unit.target());
            }
            for (int i = 0; i < units.length; i++) {
                moveReplacing(stagedTemps.get(i), targets.get(i));
                committedCount++;
            }
        } catch (IOException | RuntimeException | Error error) {
            for (int i = committedCount - 1; i >= 0; i--) {
                try {
                    if (existedBefore.get(i)) {
                        writeAtomicallyBytes(directory, targets.get(i), backups.get(i));
                    } else {
                        Files.deleteIfExists(targets.get(i));
                    }
                } catch (IOException ignored) {
                }
            }
            for (Path tmp : stagedTemps) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
            if (error instanceof IOException ioError) {
                throw new UncheckedIOException("原子写入本地安全凭据目录失败：" + directory, ioError);
            }
            if (error instanceof RuntimeException re) throw re;
            throw (Error) error;
        }
    }

    static void writeAtomicallyBytes(Path directory, Path target, byte[] bytes) throws IOException {
        Files.createDirectories(directory);
        Path tmp = null;
        try {
            tmp = Files.createTempFile(directory, target.getFileName().toString(), ".tmp");
            Files.write(tmp, bytes);
            moveReplacing(tmp, target);
            tmp = null;
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
