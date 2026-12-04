package com.example.cutdemotwo;

import com.example.cutdemotwo.contracts.nesting.ConstraintPack;
import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;
import com.example.cutdemotwo.persistence.JdbcConstraintPackStore;
import com.example.cutdemotwo.persistence.OptimizationTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Flyway V18 custom_constraint_pack 表与 JdbcConstraintPackStore MySQL 持久化集成测试。
 */
@Tag("mysql-integration")
class JdbcConstraintPackStoreIntegrationTests {

    @Test
    void jdbcStoreSupportsFullCrudAfterFlywayV18Migration() {
        DriverManagerDataSource db = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(db).cleanDisabled(true).load().migrate();

        JdbcConstraintPackStore store = new JdbcConstraintPackStore(db);
        assertTrue(store.listAll().isEmpty());

        ConstraintPack pack = new ConstraintPack(
                "mysql-laser-pro", "MySQL激光专版", 6.0, 6.0, 6.0, 6.0, 2.5, 1000L,
                false, 3.5, 45.0, false, 0.0, 20.0
        );
        ConstraintPackDescriptor created = new ConstraintPackDescriptor(
                "mysql-laser-pro", "MySQL激光专版", "用于 MySQL 双模持久化验证",
                List.of("CONTOUR", "ORTHOGONAL"), pack, Boolean.FALSE
        );
        store.save(created, "planner_a");

        var loaded = store.find("mysql-laser-pro").orElseThrow();
        assertEquals("MySQL激光专版", loaded.name());
        assertEquals(Boolean.FALSE, loaded.builtIn());
        assertEquals(20.0, loaded.pack().microJointMinEdgeMm(), 1e-6);
        assertEquals(1, store.listAll().size());

        ConstraintPack updatedPack = new ConstraintPack(
                "mysql-laser-pro", "MySQL激光专版V2", 8.0, 8.0, 6.0, 6.0, 3.0, 1200L,
                true, 4.0, 50.0, false, 0.0, 25.0
        );
        store.save(new ConstraintPackDescriptor(
                "mysql-laser-pro", "MySQL激光专版V2", "已更新",
                List.of("CONTOUR"), updatedPack, Boolean.FALSE
        ), "admin");

        var reloaded = store.find("mysql-laser-pro").orElseThrow();
        assertEquals("MySQL激光专版V2", reloaded.name());
        assertEquals(8.0, reloaded.pack().trimLeftMm(), 1e-6);
        assertEquals(25.0, reloaded.pack().microJointMinEdgeMm(), 1e-6);

        assertTrue(store.delete("mysql-laser-pro"));
        assertFalse(store.delete("mysql-laser-pro"));
        assertTrue(store.listAll().isEmpty());
    }
}
