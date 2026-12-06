package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.business.model.IntegrationProgress;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.Objects;
import java.util.function.Function;

/** Per-consumer row locking; no inventory save and no remote HTTP inside this transaction. */
public final class JdbcIntegrationDeliveryStore implements IntegrationDeliveryStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final boolean mysql;

    public JdbcIntegrationDeliveryStore(DataSource source) {
        JdbcStoreSupport.DbHandle db = JdbcStoreSupport.init(source, null, 0);
        this.jdbc = db.jdbc();
        this.transaction = db.tx();
        this.mysql = db.mysql();
    }

    @Override
    public IntegrationProgress read(String consumer) {
        String tenantId = TenantContext.currentTenantId();
        var rows = jdbc.query(
                "SELECT data_json FROM integration_delivery WHERE tenant_id=? AND consumer_id=?",
                (rs, i) -> JdbcStoreSupport.readJson(rs.getString(1), IntegrationProgress.class),
                tenantId, consumer
        );
        return rows.isEmpty() ? IntegrationProgress.empty() : rows.get(0);
    }

    @Override
    public <T> T update(String consumer, Function<IntegrationProgress, Change<T>> command) {
        String tenantId = TenantContext.currentTenantId();
        return transaction.execute(status -> {
            jdbc.update(
                    "INSERT IGNORE INTO integration_delivery (tenant_id,consumer_id,version,data_json) VALUES (?,?,0,?)",
                    tenantId, consumer, JdbcStoreSupport.writeJson(IntegrationProgress.empty())
            );
            var before = Objects.requireNonNull(jdbc.queryForObject(
                    "SELECT data_json FROM integration_delivery WHERE tenant_id=? AND consumer_id=? FOR UPDATE",
                    (rs, i) -> JdbcStoreSupport.readJson(rs.getString(1), IntegrationProgress.class),
                    tenantId, consumer
            ));
            var change = command.apply(before);
            if (!before.equals(change.progress())) {
                jdbc.update(
                        "UPDATE integration_delivery SET version=?,data_json=? WHERE tenant_id=? AND consumer_id=?",
                        before.version() + 1,
                        JdbcStoreSupport.writeJson(change.progress().withVersion(before.version() + 1)),
                        tenantId, consumer
                );
            }
            return change.result();
        });
    }

    @Override
    public long now() {
        return JdbcStoreSupport.databaseNowMillis(jdbc, mysql);
    }
}
