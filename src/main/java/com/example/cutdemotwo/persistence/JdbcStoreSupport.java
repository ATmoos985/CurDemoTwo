package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.common.JsonMapperSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * {@code persistence} 层 JDBC 公共辅助：统一数据源产品校验、事务模板装配、数据库时钟查询与共享 {@link JsonMapperSupport#DEFAULT} 解析。
 */
final class JdbcStoreSupport {
    private JdbcStoreSupport() {}

    record DbHandle(JdbcTemplate jdbc, TransactionTemplate tx, TransactionTemplate readOnlyTx, boolean mysql) {}

    static DbHandle init(DataSource source, String unsupportedMessage, int timeoutSeconds) {
        Objects.requireNonNull(source, "数据源不能为空");
        JdbcTemplate jdbc = new JdbcTemplate(source);
        String product = jdbc.execute(
                (org.springframework.jdbc.core.ConnectionCallback<String>) conn -> conn.getMetaData().getDatabaseProductName()
        );
        boolean mysql = "MySQL".equals(product);
        if (unsupportedMessage != null && !mysql && !"H2".equals(product)) {
            throw new IllegalArgumentException(unsupportedMessage + product);
        }
        DataSourceTransactionManager txManager = new DataSourceTransactionManager(source);
        TransactionTemplate tx = new TransactionTemplate(txManager);
        if (timeoutSeconds > 0) {
            tx.setTimeout(timeoutSeconds);
        }
        TransactionTemplate readOnlyTx = new TransactionTemplate(txManager);
        readOnlyTx.setReadOnly(true);
        return new DbHandle(jdbc, tx, readOnlyTx, mysql);
    }

    static long databaseNowMillis(JdbcTemplate jdbc, boolean mysql) {
        if (mysql) {
            return Objects.requireNonNull(jdbc.queryForObject("SELECT UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000", Long.class));
        }
        return Objects.requireNonNull(jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(3)", Timestamp.class)).getTime();
    }

    static <T> T readJson(String raw, Class<T> type) {
        return JsonMapperSupport.DEFAULT.readValue(raw, type);
    }

    static String writeJson(Object value) {
        return JsonMapperSupport.DEFAULT.writeValueAsString(value);
    }

    static String escapeLikePattern(String needle) {
        return (needle == null || needle.isEmpty()) ? "%%" : "%" + escapeLikeBody(needle) + "%";
    }

    static String escapeLikeJsonQuoted(String literal) {
        return "%\"" + escapeLikeBody(literal) + "\"%";
    }

    private static String escapeLikeBody(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '!' || c == '%' || c == '_') sb.append('!');
            sb.append(c);
        }
        return sb.toString();
    }

    static <T> List<HotColdModels.OrderedEntry<T>> orderedRows(JdbcTemplate jdbc, String sql, Class<T> type, Object... args) {
        return jdbc.query(sql, (rs, i) ->
                new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), readJson(rs.getString(3), type)), args);
    }

    static <T> List<HotColdModels.OrderedEntry<T>> loadOrderedByIds(
            JdbcTemplate jdbc, String table, Set<String> ids, Class<T> type, String tenantId
    ) {
        List<HotColdModels.OrderedEntry<T>> out = new ArrayList<>();
        List<String> list = new ArrayList<>(ids);
        for (int i = 0; i < list.size(); i += 100) {
            List<String> chunk = list.subList(i, Math.min(list.size(), i + 100));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Object> args = new ArrayList<>(chunk.size() + 1);
            args.addAll(chunk);
            args.add(tenantId);
            out.addAll(orderedRows(jdbc,
                    "SELECT id, sort_order, data_json FROM " + table + " WHERE id IN (" + placeholders + ") AND tenant_id = ? ORDER BY sort_order",
                    type, args.toArray()));
        }
        return out;
    }

    static <T> Optional<HotColdModels.OrderedEntry<T>> queryFirstMatching(
            JdbcTemplate jdbc, String sql, Class<T> type, Predicate<T> predicate, Object... args
    ) {
        return jdbc.query(sql,
                (org.springframework.jdbc.core.ResultSetExtractor<Optional<HotColdModels.OrderedEntry<T>>>) rs -> {
                    while (rs.next()) {
                        T val = readJson(rs.getString(3), type);
                        if (predicate.test(val)) {
                            return Optional.of(new HotColdModels.OrderedEntry<>(rs.getString(1), rs.getLong(2), val));
                        }
                    }
                    return Optional.empty();
                }, args);
    }

    static <T> Map<String, List<T>> findByColumnIn(
            JdbcTemplate jdbc, String tenantId, String table, String column, Collection<String> keys, Class<T> type
    ) {
        if (keys == null || keys.isEmpty()) return Map.of();
        Map<String, List<T>> grouped = new LinkedHashMap<>();
        List<String> distinct = new ArrayList<>();
        for (String key : keys) {
            if (key != null && !key.isBlank() && !grouped.containsKey(key)) {
                grouped.put(key, new ArrayList<>());
                distinct.add(key);
            }
        }
        if (distinct.isEmpty()) return Map.of();
        for (int i = 0; i < distinct.size(); i += 200) {
            List<String> chunk = distinct.subList(i, Math.min(distinct.size(), i + 200));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Object> args = new ArrayList<>(chunk.size() + 1);
            args.add(tenantId);
            args.addAll(chunk);
            jdbc.query("SELECT " + column + ", data_json FROM " + table + " WHERE tenant_id = ? AND " + column + " IN ("
                            + placeholders + ") ORDER BY sort_order ASC",
                    rs -> {
                        List<T> list = grouped.get(rs.getString(1));
                        if (list != null) list.add(readJson(rs.getString(2), type));
                    }, args.toArray());
        }
        return grouped;
    }

    static <T> void streamPaged(JdbcTemplate jdbc, String sql, String tenantId, Class<T> type, int batchSize, Consumer<List<T>> consumer) {
        int offset = 0;
        while (true) {
            List<T> batch = jdbc.query(sql, (rs, i) -> readJson(rs.getString(1), type), tenantId, batchSize, offset);
            if (batch.isEmpty()) break;
            consumer.accept(batch);
            if (batch.size() < batchSize) break;
            offset += batchSize;
        }
    }

    static <T> void streamBySequence(
            JdbcTemplate jdbc, String sql, String tenantId, int batchSize,
            Function<String, T> mapper, Consumer<List<T>> consumer
    ) {
        long cursor = 0L;
        while (true) {
            List<Map.Entry<Long, T>> batch = jdbc.query(sql,
                    (rs, i) -> Map.entry(rs.getLong(1), mapper.apply(rs.getString(2))),
                    tenantId, cursor, batchSize);
            if (batch.isEmpty()) break;
            consumer.accept(batch.stream().map(Map.Entry::getValue).toList());
            cursor = batch.get(batch.size() - 1).getKey();
            if (batch.size() < batchSize) break;
        }
    }
}
