package com.example.cutdemotwo.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 管理员安全管理服务：提供用户全生命周期治理（超级管理员保护、多角色兼岗、细粒度能力域授权、强制踢下线与删除）、
 * 角色权限目录输出、AI Agent 受限凭证签发与吊销，以及定期清理过期吊销表记录。
 */
@Service
public class SecurityAdminService {
    private static final Logger log = LoggerFactory.getLogger(SecurityAdminService.class);
    private static final Pattern VALID_USERNAME = Pattern.compile("^[A-Za-z0-9._-]{2,64}$");

    public record UserAccountView(
            String username,
            String displayName,
            String role,
            boolean enabled,
            long tokenVersion,
            long createdAt,
            long updatedAt,
            Long lastLoginAt,
            Long passwordUpdatedAt,
            boolean superAdmin,
            List<String> roles,
            List<String> customPermissions,
            List<String> effectivePermissions,
            String department,
            String phone,
            boolean mustChangePassword
    ) {}

    public record RoleCatalogItem(
            String role,
            String label,
            String summary,
            List<String> defaultPermissions,
            boolean protectedSuperRole
    ) {}

    public record PermissionCatalogItem(
            String permission,
            String label,
            String summary,
            String endpointsHint,
            List<String> defaultRoles
    ) {}

    public record PermissionCatalogResponse(
            String superAdminUsername,
            List<RoleCatalogItem> roles,
            List<PermissionCatalogItem> permissions
    ) {}

    public record AgentCredentialView(
            String agentId,
            String name,
            String ownerUsername,
            List<String> scopes,
            boolean enabled,
            long tokenVersion,
            String description,
            long createdAt,
            long updatedAt,
            Long expiresAt,
            Long revokedAt,
            Long lastUsedAt,
            String tenantId
    ) {
        public AgentCredentialView(
                String agentId,
                String name,
                String ownerUsername,
                List<String> scopes,
                boolean enabled,
                long tokenVersion,
                String description,
                long createdAt,
                long updatedAt,
                Long expiresAt,
                Long revokedAt,
                Long lastUsedAt
        ) {
            this(
                    agentId, name, ownerUsername, scopes, enabled, tokenVersion, description,
                    createdAt, updatedAt, expiresAt, revokedAt, lastUsedAt, AuthContext.DEFAULT_TENANT_ID
            );
        }

        public AgentCredentialView {
            scopes = scopes == null ? List.of() : List.copyOf(scopes);
            tenantId = AuthContext.normalizeTenantId(tenantId);
        }
    }

    public record IssueAgentResult(AgentCredentialView agent, String token) {}

    private final SecurityCredentialStore store;
    private final AuthService authService;
    private final Clock clock;

    @Autowired
    public SecurityAdminService(SecurityCredentialStore store, AuthService authService) {
        this(store, authService, authService.getClock());
    }

    public SecurityAdminService(SecurityCredentialStore store, AuthService authService, Clock clock) {
        this.store = store;
        this.authService = authService;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public List<UserAccountView> listUsers() {
        return listUsers(null, null, null);
    }

    public List<UserAccountView> listUsers(String query, String roleFilter, Boolean enabledFilter) {
        String cleanQuery = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String cleanRole = roleFilter == null ? "" : roleFilter.trim().toUpperCase(Locale.ROOT);
        if (isPlatformSuperAdmin()) {
            return store.listUsers().stream()
                    .map(SecurityAdminService::toUserView)
                    .filter(u -> matchesUserFilter(u, cleanQuery, cleanRole, enabledFilter))
                    .toList();
        }
        String tenantId = AuthContext.tenantId();
        List<UserAccountView> scoped = new ArrayList<>();
        for (SecurityCredentialStore.TenantMembershipRecord membership : store.listTenantMemberships(tenantId)) {
            store.findUser(membership.username())
                    .map(user -> toTenantUserView(user, membership))
                    .ifPresent(scoped::add);
        }
        return scoped.stream()
                .filter(u -> matchesUserFilter(u, cleanQuery, cleanRole, enabledFilter))
                .sorted(Comparator.comparing(UserAccountView::superAdmin).reversed()
                        .thenComparing(UserAccountView::createdAt)
                        .thenComparing(UserAccountView::username))
                .toList();
    }

    public Optional<UserAccountView> findUser(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        String clean = username.trim();
        if (isPlatformSuperAdmin()) {
            return store.findUser(clean).map(SecurityAdminService::toUserView);
        }
        String tenantId = AuthContext.tenantId();
        return store.findTenantMembership(tenantId, clean)
                .flatMap(membership -> store.findUser(clean).map(user -> toTenantUserView(user, membership)));
    }

    public boolean isSuperAdmin(String username) {
        if (username == null || username.isBlank()) return false;
        return store.findUser(username.trim()).map(SecurityCredentialStore.UserRecord::superAdmin).orElse(false);
    }

    public UserAccountView createUser(String username, String displayName, String role, String password) {
        return createUser(username, displayName, role, null, null, password, null, null, false);
    }

    public UserAccountView createUser(
            String username,
            String displayName,
            String role,
            List<String> roles,
            List<String> customPermissions,
            String password,
            String department,
            String phone,
            boolean mustChangePassword
    ) {
        String cleanUsername = requireValidUsername(username);
        String cleanRole = requireValidRole(role);
        List<String> cleanRoles = validateAndNormalizeRoles(cleanRole, roles);
        List<String> cleanPerms = AuthContext.sanitizeCustomPermissions(customPermissions);
        String cleanDisplay = (displayName == null || displayName.isBlank()) ? cleanUsername : displayName.trim();
        if (password == null || password.length() < 6) {
            throw new IllegalArgumentException("初始密码长度不能少于 6 位");
        }
        long nowMs = clock.millis();
        String targetTenant = AuthContext.tenantId();
        SecurityCredentialStore.UserRecord newUser = new SecurityCredentialStore.UserRecord(
                cleanUsername,
                cleanDisplay,
                cleanRole,
                PasswordHasher.hash(password),
                true,
                1L,
                nowMs,
                nowMs,
                null,
                nowMs,
                false,
                cleanRoles,
                cleanPerms,
                blankToNull(department),
                blankToNull(phone),
                mustChangePassword
        );
        SecurityCredentialStore.UserRecord created = store.createUserWithMembership(
                newUser,
                new SecurityCredentialStore.TenantMembershipRecord(
                        targetTenant,
                        newUser.username(),
                        newUser.role(),
                        newUser.roles(),
                        newUser.customPermissions(),
                        nowMs
                )
        );
        return toUserView(created);
    }

    public UserAccountView updateUser(String username, String displayName, String role) {
        String cleanUsername = requireValidUsername(username);
        String cleanRole = requireValidRole(role);
        String cleanDisplay = (displayName == null || displayName.isBlank()) ? cleanUsername : displayName.trim();
        return updateUserGovernance(
                cleanUsername,
                cleanDisplay,
                cleanRole,
                AuthContext.normalizeRoles(cleanRole, null),
                null,
                false,
                null,
                null
        );
    }

    public UserAccountView updateUserGovernance(
            String username,
            String displayName,
            String role,
            List<String> roles,
            List<String> customPermissions,
            boolean resetPermissionsToDefault,
            String department,
            String phone
    ) {
        String cleanUsername = requireValidUsername(username);
        String callerTenantId = AuthContext.tenantId();
        boolean platformSuperAdmin = isPlatformSuperAdmin();
        SecurityCredentialStore.TenantMembershipRecord callerMembership = null;
        if (!platformSuperAdmin) {
            callerMembership = requireTargetInCallerTenant(cleanUsername, callerTenantId);
        }
        SecurityCredentialStore.UserRecord existing = store.findUser(cleanUsername)
                .orElseThrow(() -> new IllegalArgumentException("用户不存在：" + cleanUsername));
        if (!platformSuperAdmin && existing.superAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员（admin）可变更超级管理员账户配置");
        }

        String baseRole = callerMembership != null ? callerMembership.role() : existing.role();
        List<String> baseRoles = callerMembership != null ? callerMembership.roles() : existing.roles();
        List<String> baseCustomPerms = callerMembership != null ? callerMembership.customPermissions() : existing.customPermissions();
        String cleanRole = (role == null || role.isBlank()) ? baseRole : requireValidRole(role);
        List<String> cleanRoles = roles == null
                ? AuthContext.normalizeRoles(cleanRole, baseRoles.contains(cleanRole) ? baseRoles : List.of(cleanRole))
                : validateAndNormalizeRoles(cleanRole, roles);
        List<String> nextCustomPerms;
        if (resetPermissionsToDefault) {
            nextCustomPerms = null;
        } else if (customPermissions != null) {
            nextCustomPerms = AuthContext.sanitizeCustomPermissions(customPermissions);
        } else {
            nextCustomPerms = baseCustomPerms;
        }

        if (!platformSuperAdmin && hasOtherTenantMembership(cleanUsername, callerTenantId)) {
            SecurityCredentialStore.TenantMembershipRecord updatedMembership = store.upsertTenantMembership(
                    new SecurityCredentialStore.TenantMembershipRecord(
                            callerTenantId,
                            cleanUsername,
                            cleanRole,
                            cleanRoles,
                            nextCustomPerms,
                            callerMembership.joinedAt()
                    )
            );
            boolean authorityChanged = !callerMembership.role().equals(cleanRole)
                    || !callerMembership.roles().equals(cleanRoles)
                    || !Objects.equals(callerMembership.customPermissions(), nextCustomPerms);
            SecurityCredentialStore.UserRecord latestUser = authorityChanged
                    ? store.bumpTokenVersion(cleanUsername, clock.millis())
                    : existing;
            return toTenantUserView(latestUser, updatedMembership);
        }

        String cleanDisplay = (displayName == null || displayName.isBlank()) ? existing.displayName() : displayName.trim();
        String nextDept = department != null ? blankToNull(department) : existing.department();
        String nextPhone = phone != null ? blankToNull(phone) : existing.phone();
        SecurityCredentialStore.UserRecord updated = store.updateUserGovernance(
                cleanUsername,
                cleanDisplay,
                cleanRole,
                cleanRoles,
                nextCustomPerms,
                nextDept,
                nextPhone,
                clock.millis()
        );
        Optional<SecurityCredentialStore.TenantMembershipRecord> existingMembership =
                callerMembership != null ? Optional.of(callerMembership) : store.findTenantMembership(callerTenantId, cleanUsername);
        if (existingMembership.isPresent()) {
            SecurityCredentialStore.TenantMembershipRecord synced = store.upsertTenantMembership(
                    new SecurityCredentialStore.TenantMembershipRecord(
                            callerTenantId,
                            updated.username(),
                            updated.role(),
                            updated.roles(),
                            updated.customPermissions(),
                            existingMembership.get().joinedAt()
                    )
            );
            return platformSuperAdmin ? toUserView(updated) : toTenantUserView(updated, synced);
        }
        return toUserView(updated);
    }

    public UserAccountView updateUserStatus(String username, boolean enabled) {
        String cleanUsername = requireValidUsername(username);
        String callerTenantId = AuthContext.tenantId();
        SecurityCredentialStore.TenantMembershipRecord callerMembership = null;
        if (!isPlatformSuperAdmin()) {
            callerMembership = requireTargetInCallerTenant(cleanUsername, callerTenantId);
            requireSingleTenantForGlobalMutation(cleanUsername, callerTenantId, "修改账号启停状态");
        }
        SecurityCredentialStore.UserRecord updated = store.updateUserStatus(cleanUsername, enabled, clock.millis());
        if (!enabled) {
            store.revokeAllRefreshTokensForUser(cleanUsername, clock.millis());
        }
        return callerMembership != null ? toTenantUserView(updated, callerMembership) : toUserView(updated);
    }

    public long resetUserPassword(String username, String newPassword) {
        return resetUserPassword(username, newPassword, false);
    }

    public long resetUserPassword(String username, String newPassword, boolean mustChangePassword) {
        String cleanUsername = requireValidUsername(username);
        if (!isPlatformSuperAdmin()) {
            String callerTenantId = AuthContext.tenantId();
            requireTargetInCallerTenant(cleanUsername, callerTenantId);
            requireNotSuperAdminTarget(cleanUsername, "重置超级管理员密码");
            requireSingleTenantForGlobalMutation(cleanUsername, callerTenantId, "重置登录密码");
        }
        if (newPassword == null || newPassword.length() < 6) {
            throw new IllegalArgumentException("重置密码长度不能少于 6 位");
        }
        SecurityCredentialStore.UserRecord updated = store.updatePassword(
                cleanUsername, PasswordHasher.hash(newPassword), mustChangePassword, clock.millis()
        );
        store.revokeAllRefreshTokensForUser(cleanUsername, clock.millis());
        return updated.tokenVersion();
    }

    public UserAccountView forceLogoutUser(String username) {
        String cleanUsername = requireValidUsername(username);
        SecurityCredentialStore.TenantMembershipRecord callerMembership = null;
        if (!isPlatformSuperAdmin()) {
            String callerTenantId = AuthContext.tenantId();
            callerMembership = requireTargetInCallerTenant(cleanUsername, callerTenantId);
            requireNotSuperAdminTarget(cleanUsername, "对超级管理员执行强制下线");
            requireSingleTenantForGlobalMutation(cleanUsername, callerTenantId, "执行强制下线");
        }
        SecurityCredentialStore.UserRecord updated = store.bumpTokenVersion(cleanUsername, clock.millis());
        store.revokeAllRefreshTokensForUser(cleanUsername, clock.millis());
        return callerMembership != null ? toTenantUserView(updated, callerMembership) : toUserView(updated);
    }

    public void deleteUser(String username, String actorUsername) {
        String cleanUsername = requireValidUsername(username);
        if (actorUsername != null && Objects.equals(cleanUsername, actorUsername.trim())) {
            throw new IllegalStateException("不能删除当前正在登录的本人账号");
        }
        if (!isPlatformSuperAdmin()) {
            String callerTenantId = AuthContext.tenantId();
            requireTargetInCallerTenant(cleanUsername, callerTenantId);
            requireNotSuperAdminTarget(cleanUsername, "操作超级管理员账户");
            requireSingleTenantForGlobalMutation(cleanUsername, callerTenantId, "删除全局用户账号");
        }
        store.deleteUser(cleanUsername);
    }

    public PermissionCatalogResponse getPermissionCatalog() {
        List<RoleCatalogItem> roles = List.of(
                new RoleCatalogItem(
                        AuthContext.ROLE_ADMIN,
                        "系统管理员",
                        "全站业务与安全治理（其中 admin 为不可禁用/不可删减权限的超级管理员）",
                        AuthContext.defaultPermissionsForRole(AuthContext.ROLE_ADMIN),
                        false
                ),
                new RoleCatalogItem(
                        AuthContext.ROLE_PLANNER,
                        "排产计划员",
                        "需求池维护、纸样模板、工作台试排确认落库、方案冲销与工单开工",
                        AuthContext.defaultPermissionsForRole(AuthContext.ROLE_PLANNER),
                        false
                ),
                new RoleCatalogItem(
                        AuthContext.ROLE_OPERATOR,
                        "裁床操作员",
                        "执行单开工、车间裁切报工与完工反馈",
                        AuthContext.defaultPermissionsForRole(AuthContext.ROLE_OPERATOR),
                        false
                ),
                new RoleCatalogItem(
                        AuthContext.ROLE_INSPECTOR,
                        "质检员",
                        "来料验布打标、放行/拒收、成品复检判废与瑕疵批量导入",
                        AuthContext.defaultPermissionsForRole(AuthContext.ROLE_INSPECTOR),
                        false
                ),
                new RoleCatalogItem(
                        AuthContext.ROLE_WAREHOUSE,
                        "仓储管理员",
                        "采购入库、领退料、移库、盘点、卷料/料头批量导入与报废核销",
                        AuthContext.defaultPermissionsForRole(AuthContext.ROLE_WAREHOUSE),
                        false
                ),
                new RoleCatalogItem(
                        AuthContext.ROLE_DEMO,
                        "演示专员",
                        "精简展示岗位，仅可浏览品牌概览宣传页与示例沙盒纯计算试算",
                        AuthContext.defaultPermissionsForRole(AuthContext.ROLE_DEMO),
                        false
                )
        );
        List<PermissionCatalogItem> permissions = List.of(
                new PermissionCatalogItem(
                        AuthContext.PERM_READ_ONLY,
                        "全站只读浏览与导出",
                        "查看需求池、工作台、方案工单、库存台账、质检报告与批量导出 ZIP",
                        "GET/HEAD /api/v2/*、POST /api/v2/exports/batch-zip",
                        List.of(AuthContext.ROLE_ADMIN, AuthContext.ROLE_PLANNER, AuthContext.ROLE_OPERATOR,
                                AuthContext.ROLE_INSPECTOR, AuthContext.ROLE_WAREHOUSE, AuthContext.ROLE_DEMO)
                ),
                new PermissionCatalogItem(
                        AuthContext.PERM_PLAN_WRITE,
                        "需求排产与方案落库",
                        "新建/编辑待排订单、维护纸样模板、确认方案落库、作废草案与报工冲销",
                        "/api/v2/demand-pool、/demand-templates、/workbench、/schemes/*、/reverse",
                        List.of(AuthContext.ROLE_ADMIN, AuthContext.ROLE_PLANNER)
                ),
                new PermissionCatalogItem(
                        AuthContext.PERM_EXECUTION_WRITE,
                        "裁床开工与完工报工",
                        "执行单开工、车间报工确认、方案完工提交与 MES 派工执行反馈",
                        "/api/v2/execution-orders、/cutting/report-confirm、/mes/schemes/*/dispatch",
                        List.of(AuthContext.ROLE_ADMIN, AuthContext.ROLE_PLANNER, AuthContext.ROLE_OPERATOR)
                ),
                new PermissionCatalogItem(
                        AuthContext.PERM_QUALITY_WRITE,
                        "质检验布与复检处置",
                        "来料验布打标、放行/拒收、疵点作废、批量导入瑕疵与成品复检判废/撤销",
                        "/api/v2/quality/*、/inspection/*、/inventory/import/defects、/quality-dispositions",
                        List.of(AuthContext.ROLE_ADMIN, AuthContext.ROLE_INSPECTOR)
                ),
                new PermissionCatalogItem(
                        AuthContext.PERM_WAREHOUSE_WRITE,
                        "仓储出入库与卷料核销",
                        "采购入库单、领退料单、移库单、盘点单、卷料/料头批量导入及报废登记",
                        "/api/v2/inventory-receipts、/material-issues、/inventory-transfers、/inventory-counts、/scrap",
                        List.of(AuthContext.ROLE_ADMIN, AuthContext.ROLE_WAREHOUSE)
                ),
                new PermissionCatalogItem(
                        AuthContext.PERM_ADMIN_SECURITY,
                        "系统治理·用户·Agent·审计",
                        "管理操作员账号与多角色授权、重置口令、强制下线、全站 Agent 凭证及审计日志",
                        "/api/v2/users/**、/api/v2/permissions/**、/api/v2/agents/**、/api/v2/audit-logs/**、/actuator/**",
                        List.of(AuthContext.ROLE_ADMIN)
                )
        );
        return new PermissionCatalogResponse(AuthService.SUPER_ADMIN_USERNAME, roles, permissions);
    }

    public List<AgentCredentialView> listAgents() {
        List<SecurityCredentialStore.AgentRecord> agents = isPlatformSuperAdmin()
                ? store.listAgents()
                : store.listAgentsByTenant(AuthContext.tenantId());
        return agents.stream().map(SecurityAdminService::toAgentView).toList();
    }

    public List<AgentCredentialView> listAgentsByOwner(String ownerUsername) {
        if (ownerUsername == null || ownerUsername.isBlank()) {
            return List.of();
        }
        String owner = ownerUsername.trim();
        AuthContext.Principal principal = AuthContext.current();
        boolean tenantScoped = authService != null && authService.isEnabled()
                && principal != null && principal.authenticated();
        List<SecurityCredentialStore.AgentRecord> agents = tenantScoped
                ? store.listAgentsByTenant(AuthContext.tenantId())
                : store.listAgents();
        return agents.stream()
                .filter(a -> owner.equals(a.ownerUsername()))
                .map(SecurityAdminService::toAgentView)
                .toList();
    }

    public Optional<AgentCredentialView> findAgent(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            return Optional.empty();
        }
        Optional<SecurityCredentialStore.AgentRecord> found = store.findAgent(agentId.trim());
        if (!isPlatformSuperAdmin()) {
            String tenantId = AuthContext.tenantId();
            found = found.filter(a -> tenantId.equals(AuthContext.normalizeTenantId(a.tenantId())));
        }
        return found.map(SecurityAdminService::toAgentView);
    }

    public IssueAgentResult issueAgent(
            String name,
            List<String> scopes,
            String description,
            Long ttlHours,
            String ownerUsername
    ) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Agent 名称不能为空");
        }
        List<String> cleanScopes = sanitizeScopes(scopes);
        if (cleanScopes.isEmpty()) {
            throw new IllegalArgumentException("必须至少为 AI Agent 分配一个合法作用域（scopes）");
        }
        long nowMs = clock.millis();
        long effectiveHours = (ttlHours != null && ttlHours > 0) ? ttlHours : 720L;
        Long expiresAt = nowMs + effectiveHours * 3600_000L;
        String cleanOwner = (ownerUsername == null || ownerUsername.isBlank()) ? "ADMIN" : ownerUsername.trim();
        String agentId = "AGT-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(Locale.ROOT);
        String tenantId = AuthContext.tenantId();
        SecurityCredentialStore.AgentRecord record = new SecurityCredentialStore.AgentRecord(
                agentId,
                name.trim(),
                cleanOwner,
                cleanScopes,
                true,
                1L,
                description == null ? null : description.trim(),
                nowMs,
                nowMs,
                expiresAt,
                null,
                null,
                tenantId
        );
        SecurityCredentialStore.AgentRecord saved = store.createAgent(record);
        String token = authService.issueAgentToken(saved, effectiveHours * 3600L);
        return new IssueAgentResult(toAgentView(saved), token);
    }

    public AgentCredentialView revokeAgent(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            throw new IllegalArgumentException("agentId 不能为空");
        }
        String cleanId = agentId.trim();
        SecurityCredentialStore.AgentRecord existing = store.findAgent(cleanId)
                .orElseThrow(() -> new IllegalArgumentException("Agent 不存在：" + cleanId));
        if (!isPlatformSuperAdmin()
                && !AuthContext.tenantId().equals(AuthContext.normalizeTenantId(existing.tenantId()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权吊销其他工作区的 AI Agent 凭证");
        }
        SecurityCredentialStore.AgentRecord updated = store.revokeAgent(cleanId, clock.millis());
        return toAgentView(updated);
    }

    @Scheduled(fixedDelay = 3_600_000L, initialDelay = 300_000L)
    public void purgeExpiredTokenRevocations() {
        try {
            long nowMs = clock.millis();
            int deleted = store.purgeExpiredRevocations(nowMs);
            int deletedRefresh = store.purgeExpiredRefreshTokens(nowMs);
            if (deleted > 0 || deletedRefresh > 0) {
                log.debug("已清理过期令牌吊销记录 {} 条、过期刷新令牌 {} 条", deleted, deletedRefresh);
            }
        } catch (RuntimeException ex) {
            log.warn("清理过期令牌吊销记录失败", ex);
        }
    }

    private static List<String> sanitizeScopes(List<String> scopes) {
        if (scopes == null || scopes.isEmpty()) {
            return List.of();
        }
        return scopes.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(s -> s.trim().toUpperCase(Locale.ROOT))
                .map(s -> {
                    if (!AuthContext.AGENT_ALLOWED_SCOPES.contains(s)) {
                        throw new IllegalArgumentException("不支持的 AI Agent 作用域：" + s);
                    }
                    return s;
                })
                .distinct()
                .toList();
    }

    private static List<String> validateAndNormalizeRoles(String primaryRole, List<String> extraRoles) {
        if (extraRoles != null) {
            for (String r : extraRoles) {
                if (r != null && !r.isBlank() && !AuthContext.ALL_ROLES.contains(r.trim().toUpperCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("不支持的用户角色：" + r);
                }
            }
        }
        return AuthContext.normalizeRoles(primaryRole, extraRoles);
    }

    private static String requireValidUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("用户名不能为空");
        }
        String trimmed = username.trim();
        if (!VALID_USERNAME.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("用户名仅支持 2-64 位字母、数字及 . _ -");
        }
        return trimmed;
    }

    private static String requireValidRole(String role) {
        if (role == null || role.isBlank()) {
            throw new IllegalArgumentException("角色不能为空");
        }
        String upper = role.trim().toUpperCase(Locale.ROOT);
        if (!AuthContext.ALL_ROLES.contains(upper)) {
            throw new IllegalArgumentException("不支持的用户角色：" + role);
        }
        return upper;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private boolean isPlatformSuperAdmin() {
        if (authService == null || !authService.isEnabled()) {
            return true;
        }
        AuthContext.Principal principal = AuthContext.current();
        if (principal == null || !principal.authenticated()) {
            return true;
        }
        return principal.superAdmin() && AuthContext.DEFAULT_TENANT_ID.equals(principal.tenantId());
    }

    private SecurityCredentialStore.TenantMembershipRecord requireTargetInCallerTenant(String username, String tenantId) {
        return store.findTenantMembership(tenantId, username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "目标用户不属于当前工作区，无权执行该操作"));
    }

    private void requireNotSuperAdminTarget(String username, String actionDesc) {
        if (isSuperAdmin(username)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员（admin）可" + actionDesc);
        }
    }

    private boolean hasOtherTenantMembership(String username, String callerTenantId) {
        return store.listUserMemberships(username).stream()
                .anyMatch(m -> !callerTenantId.equals(m.tenantId()));
    }

    private void requireSingleTenantForGlobalMutation(String username, String callerTenantId, String actionDesc) {
        if (hasOtherTenantMembership(username, callerTenantId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "该用户同时归属其他工作区，当前工作区管理员无权" + actionDesc
            );
        }
    }

    private static boolean matchesUserFilter(
            UserAccountView u,
            String cleanQuery,
            String cleanRole,
            Boolean enabledFilter
    ) {
        if (enabledFilter != null && u.enabled() != enabledFilter) {
            return false;
        }
        if (!cleanRole.isEmpty() && !"ALL".equals(cleanRole)) {
            boolean hasRole = cleanRole.equalsIgnoreCase(u.role())
                    || u.roles().stream().anyMatch(r -> cleanRole.equalsIgnoreCase(r));
            if (!hasRole) return false;
        }
        if (!cleanQuery.isEmpty()) {
            String uName = u.username().toLowerCase(Locale.ROOT);
            String dName = (u.displayName() == null ? "" : u.displayName()).toLowerCase(Locale.ROOT);
            String dept = (u.department() == null ? "" : u.department()).toLowerCase(Locale.ROOT);
            String phone = (u.phone() == null ? "" : u.phone()).toLowerCase(Locale.ROOT);
            return uName.contains(cleanQuery) || dName.contains(cleanQuery)
                    || dept.contains(cleanQuery) || phone.contains(cleanQuery);
        }
        return true;
    }

    private static UserAccountView toUserView(SecurityCredentialStore.UserRecord r) {
        return new UserAccountView(
                r.username(),
                r.displayName(),
                r.role(),
                r.enabled(),
                r.tokenVersion(),
                r.createdAt(),
                r.updatedAt(),
                r.lastLoginAt(),
                r.passwordUpdatedAt(),
                r.superAdmin(),
                r.roles(),
                r.customPermissions(),
                r.effectivePermissions(),
                r.department(),
                r.phone(),
                r.mustChangePassword()
        );
    }

    private static UserAccountView toTenantUserView(
            SecurityCredentialStore.UserRecord r,
            SecurityCredentialStore.TenantMembershipRecord m
    ) {
        boolean effectiveSuperAdmin = r.superAdmin() && AuthContext.DEFAULT_TENANT_ID.equals(m.tenantId());
        String effectiveRole = effectiveSuperAdmin ? AuthContext.ROLE_ADMIN : m.role();
        List<String> effectiveRoles = effectiveSuperAdmin ? List.of(AuthContext.ROLE_ADMIN) : m.roles();
        List<String> effectiveCustomPerms = effectiveSuperAdmin ? null : m.customPermissions();
        List<String> effectivePerms = effectiveSuperAdmin
                ? AuthContext.ALL_PERMISSIONS
                : m.effectivePermissions(false);
        return new UserAccountView(
                r.username(),
                r.displayName(),
                effectiveRole,
                r.enabled(),
                r.tokenVersion(),
                r.createdAt(),
                r.updatedAt(),
                r.lastLoginAt(),
                r.passwordUpdatedAt(),
                effectiveSuperAdmin,
                effectiveRoles,
                effectiveCustomPerms,
                effectivePerms,
                r.department(),
                r.phone(),
                r.mustChangePassword()
        );
    }

    private static AgentCredentialView toAgentView(SecurityCredentialStore.AgentRecord r) {
        return new AgentCredentialView(
                r.agentId(),
                r.name(),
                r.ownerUsername(),
                r.scopes(),
                r.enabled(),
                r.tokenVersion(),
                r.description(),
                r.createdAt(),
                r.updatedAt(),
                r.expiresAt(),
                r.revokedAt(),
                r.lastUsedAt(),
                r.tenantId()
        );
    }
}
