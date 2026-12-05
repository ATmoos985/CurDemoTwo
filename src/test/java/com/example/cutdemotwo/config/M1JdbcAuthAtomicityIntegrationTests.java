package com.example.cutdemotwo.config;

import com.example.cutdemotwo.persistence.OptimizationTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * M1 JDBC 原子事务与多租户权限治理集成测试（MySQL 8.4 / H2 MySQL 模式双兼容）。
 */
@Tag("mysql-integration")
class M1JdbcAuthAtomicityIntegrationTests {
    private static final String TEST_SECRET = "m1-jdbc-auth-atomicity-secret-2026";

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @Test
    void jdbcRegisterAndInviteAcceptanceRollBackAtomicallyOnMidTransactionFailure() throws Exception {
        DataSource rawDs = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(rawDs).cleanDisabled(true).load().migrate();
        JdbcTemplate rawJdbc = new JdbcTemplate(rawDs);

        FaultInjectingDataSource faultDs = new FaultInjectingDataSource(rawDs);
        JdbcSecurityCredentialStore store = new JdbcSecurityCredentialStore(faultDs);
        Clock clock = Clock.fixed(Instant.parse("2026-12-06T05:00:00Z"), ZoneOffset.UTC);
        AuthService authService = new AuthService(true, TEST_SECRET, "", 4, 14, clock, store, false);

        // 1. 自助注册在插入 saas_tenant_membership 阶段失败 -> sys_user 与 saas_tenant 必须全部回滚
        faultDs.failOnSql("INSERT INTO saas_tenant_membership");
        assertThrows(DataAccessException.class, () ->
                authService.registerTenantAndOwner("回滚织造厂", "curtain", "rollback_owner", "李总", "Pass123456"));
        faultDs.clearFault();

        assertEquals(0, rawJdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username = ?", Integer.class, "rollback_owner"));
        assertEquals(0, rawJdbc.queryForObject(
                "SELECT COUNT(*) FROM saas_tenant WHERE name = ?", Integer.class, "回滚织造厂"));
        assertEquals(0, rawJdbc.queryForObject(
                "SELECT COUNT(*) FROM saas_tenant_membership WHERE username = ?", Integer.class, "rollback_owner"));

        // 2. 正常注册一个租户与邀请码
        var reg = authService.registerTenantAndOwner("可靠工厂", "curtain", "solid_owner", "周厂长", "Pass123456");
        var invite1 = authService.createTenantInvite(reg.tenantId(), AuthContext.ROLE_PLANNER, "solid_owner", null, 24L);

        // 2a. 新用户接受邀请时若插入成员关系失败 -> 邀请码不得被消费，sys_user 不得残留
        faultDs.failOnSql("INSERT INTO saas_tenant_membership");
        assertThrows(DataAccessException.class, () ->
                authService.acceptTenantInvite(invite1.inviteCode(), null, "invite_rollback_user", "失败受邀", "Pass123456"));
        faultDs.clearFault();

        assertEquals(0, rawJdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username = ?", Integer.class, "invite_rollback_user"));
        assertNull(rawJdbc.queryForObject(
                "SELECT used_by FROM saas_tenant_invite WHERE invite_code = ?", String.class, invite1.inviteCode()),
                "中途失败时一次性邀请码绝不可被白白消耗");
        assertTrue(authService.previewInvite(invite1.inviteCode()).valid());

        // 2b. 已有用户接受邀请时若插入成员关系失败 -> 邀请码不得被消费，成员关系无残留
        faultDs.failOnSql("INSERT INTO saas_tenant_membership");
        assertThrows(DataAccessException.class, () ->
                authService.acceptTenantInvite(invite1.inviteCode(), "planner", null, null, null));
        faultDs.clearFault();
        assertNull(rawJdbc.queryForObject(
                "SELECT used_by FROM saas_tenant_invite WHERE invite_code = ?", String.class, invite1.inviteCode()));
        assertTrue(store.findTenantMembership(reg.tenantId(), "planner").isEmpty());

        // 3. 并发争抢同一邀请码，仅允许 1 个成功，其余失败且无残留污染
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch ready = new CountDownLatch(4);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                final String uname = "racer_" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    try {
                        authService.acceptTenantInvite(invite1.inviteCode(), null, uname, uname, "RacerPass123");
                        return true;
                    } catch (IllegalStateException conflict) {
                        return false;
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            int successes = 0;
            for (Future<Boolean> f : futures) {
                if (f.get(10, TimeUnit.SECONDS)) successes++;
            }
            assertEquals(1, successes, "同一邀请码并发消费只能成功 1 次");
            assertEquals(2, store.listTenantMemberships(reg.tenantId()).size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void jdbcEnforcesZeroMembershipIsolationAndDefaultDowngradeGovernance() {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).cleanDisabled(true).load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        JdbcSecurityCredentialStore store = new JdbcSecurityCredentialStore(ds);
        Clock clock = Clock.fixed(Instant.parse("2026-12-06T06:00:00Z"), ZoneOffset.UTC);
        AuthService authService = new AuthService(true, TEST_SECRET, "", 4, 14, clock, store, false);
        SecurityAdminService adminService = new SecurityAdminService(store, authService, clock);

        // 直接往 sys_user 写入一个零成员非超管用户，模拟异常孤立状态
        long nowMs = clock.millis();
        jdbc.update(
                "INSERT INTO sys_user(username, display_name, role, password_hash, enabled, token_version, created_at, updated_at, is_super_admin, roles_json, must_change_password) "
                        + "VALUES (?, ?, ?, ?, TRUE, 1, ?, ?, FALSE, ?, FALSE)",
                "jdbc_orphan", "孤立用户", AuthContext.ROLE_ADMIN, PasswordHasher.hash("Orphan123"),
                nowMs, nowMs, "[\"ADMIN\"]"
        );
        assertTrue(authService.authenticate("jdbc_orphan", "Orphan123").isEmpty(),
                "JDBC 模式下零成员非超管用户严禁自动加入 default 登录");
        assertThrows(SecurityException.class, () -> authService.switchTenant("jdbc_orphan", AuthContext.DEFAULT_TENANT_ID));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM saas_tenant_membership WHERE username = ?", Integer.class, "jdbc_orphan"));

        // JB-B4 JDBC 端到端验证：default 非超管管理员降级跨多租户用户 planner
        var platformAdmin = authService.authenticate("admin", "admin123").orElseThrow();
        AuthContext.set(authService.verifyToken(platformAdmin.token()).orElseThrow());
        adminService.createUser("jdbc_def_mgr", "默认管理员", AuthContext.ROLE_ADMIN, "MgrPass123");

        var regB = authService.registerTenantAndOwner("远航布艺", "curtain", "yuanhang_admin", "赵总", "Pass123456");
        var inv = authService.createTenantInvite(regB.tenantId(), AuthContext.ROLE_WAREHOUSE, "yuanhang_admin", null, 24L);
        authService.acceptTenantInvite(inv.inviteCode(), "planner", null, null, null);

        var mgrLogin = authService.authenticate("jdbc_def_mgr", "MgrPass123").orElseThrow();
        AuthContext.set(authService.verifyToken(mgrLogin.token()).orElseThrow());
        adminService.updateUserGovernance(
                "planner", "排程员", AuthContext.ROLE_DEMO, List.of(AuthContext.ROLE_DEMO), null, false, null, null);

        var plannerInDefault = authService.authenticate("planner", "planner123").orElseThrow();
        assertEquals(AuthContext.DEFAULT_TENANT_ID, plannerInDefault.tenantId());
        assertEquals(AuthContext.ROLE_DEMO, plannerInDefault.role());
        assertEquals(List.of(AuthContext.PERM_READ_ONLY), plannerInDefault.permissions());
        assertEquals(AuthContext.ROLE_WAREHOUSE, authService.switchTenant("planner", regB.tenantId()).role());
    }

    private static final class FaultInjectingDataSource implements DataSource {
        private final DataSource delegate;
        private final AtomicReference<String> failSqlContains = new AtomicReference<>();

        FaultInjectingDataSource(DataSource delegate) {
            this.delegate = delegate;
        }

        void failOnSql(String sqlSubstring) {
            failSqlContains.set(sqlSubstring);
        }

        void clearFault() {
            failSqlContains.set(null);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return wrapConnection(delegate.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return wrapConnection(delegate.getConnection(username, password));
        }

        private Connection wrapConnection(Connection realConn) {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        try {
                            Object result = method.invoke(realConn, args);
                            if ("prepareStatement".equals(method.getName())
                                    && result instanceof PreparedStatement ps
                                    && args != null && args.length > 0 && args[0] instanceof String sql) {
                                return wrapPreparedStatement(ps, sql);
                            }
                            return result;
                        } catch (InvocationTargetException ex) {
                            throw ex.getTargetException();
                        }
                    }
            );
        }

        private PreparedStatement wrapPreparedStatement(PreparedStatement realPs, String sql) {
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class},
                    (proxy, method, args) -> {
                        String targetSql = failSqlContains.get();
                        if (targetSql != null && method.getName().startsWith("execute") && sql.contains(targetSql)) {
                            throw new SQLException("Simulated mid-transaction failure for SQL: " + targetSql);
                        }
                        try {
                            return method.invoke(realPs, args);
                        } catch (InvocationTargetException ex) {
                            throw ex.getTargetException();
                        }
                    }
            );
        }

        @Override public PrintWriter getLogWriter() throws SQLException { return delegate.getLogWriter(); }
        @Override public void setLogWriter(PrintWriter out) throws SQLException { delegate.setLogWriter(out); }
        @Override public void setLoginTimeout(int seconds) throws SQLException { delegate.setLoginTimeout(seconds); }
        @Override public int getLoginTimeout() throws SQLException { return delegate.getLoginTimeout(); }
        @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException { return delegate.getParentLogger(); }
        @Override public <T> T unwrap(Class<T> iface) throws SQLException { return delegate.unwrap(iface); }
        @Override public boolean isWrapperFor(Class<?> iface) throws SQLException { return delegate.isWrapperFor(iface); }
    }
}
