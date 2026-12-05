package com.example.cutdemotwo.config;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 请求级认证主体上下文（ThreadLocal）。
 * 由 {@link AuthSecurityFilter} 在进入过滤链前写入，并在 finally 中严格清理，避免线程复用串号。
 */
public final class AuthContext {
    public static final String DEFAULT_TENANT_ID = "default";
    private static final Pattern VALID_TENANT_ID = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,62}$");

    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_PLANNER = "PLANNER";
    public static final String ROLE_OPERATOR = "OPERATOR";
    public static final String ROLE_INSPECTOR = "INSPECTOR";
    public static final String ROLE_WAREHOUSE = "WAREHOUSE";
    public static final String ROLE_DEMO = "DEMO";
    public static final String ROLE_AGENT = "AGENT";

    public static final String ACTOR_USER = "USER";
    public static final String ACTOR_AGENT = "AGENT";

    public static final String SCOPE_DEMAND_READ = "DEMAND_READ";
    public static final String SCOPE_DEMAND_WRITE = "DEMAND_WRITE";
    public static final String SCOPE_INVENTORY_READ = "INVENTORY_READ";
    public static final String SCOPE_PLAN_COMPUTE = "PLAN_COMPUTE";
    public static final String SCOPE_DRAFT_WRITE = "DRAFT_WRITE";

    public static final String PERM_READ_ONLY = "READ_ONLY";
    public static final String PERM_PLAN_WRITE = "PLAN_WRITE";
    public static final String PERM_EXECUTION_WRITE = "EXECUTION_WRITE";
    public static final String PERM_QUALITY_WRITE = "QUALITY_WRITE";
    public static final String PERM_WAREHOUSE_WRITE = "WAREHOUSE_WRITE";
    public static final String PERM_ADMIN_SECURITY = "ADMIN_SECURITY";

    public static final List<String> ALL_PERMISSIONS = List.of(
            PERM_READ_ONLY,
            PERM_PLAN_WRITE,
            PERM_EXECUTION_WRITE,
            PERM_QUALITY_WRITE,
            PERM_WAREHOUSE_WRITE,
            PERM_ADMIN_SECURITY
    );

    public static final Set<String> ALL_PERMISSION_SET = Set.copyOf(ALL_PERMISSIONS);

    public static final Set<String> ALL_ROLES = Set.of(
            ROLE_ADMIN, ROLE_PLANNER, ROLE_OPERATOR, ROLE_INSPECTOR, ROLE_WAREHOUSE, ROLE_DEMO
    );

    public static final Set<String> AGENT_ALLOWED_SCOPES = Set.of(
            SCOPE_DEMAND_READ,
            SCOPE_DEMAND_WRITE,
            SCOPE_INVENTORY_READ,
            SCOPE_PLAN_COMPUTE,
            SCOPE_DRAFT_WRITE
    );

    public static final Principal LOCAL_PRINCIPAL = new Principal(
            "LOCAL", "本地免登模式", ROLE_ADMIN, List.of(ROLE_ADMIN), false,
            ACTOR_USER, null, List.of(), null, 0L, true, ALL_PERMISSIONS, DEFAULT_TENANT_ID
    );

    public static final Principal MES_INTEGRATION_PRINCIPAL = new Principal(
            "mes-integration", "MES 集成系统", ROLE_ADMIN, List.of(ROLE_ADMIN), true,
            ACTOR_USER, null, List.of(), null, 0L, true, ALL_PERMISSIONS, DEFAULT_TENANT_ID
    );

    public record Principal(
            String username,
            String displayName,
            String role,
            List<String> roles,
            boolean authenticated,
            String actorType,
            String agentId,
            List<String> scopes,
            String jti,
            long tokenVersion,
            boolean superAdmin,
            List<String> permissions,
            String tenantId
    ) {
        public Principal(String username, String displayName, String role, List<String> roles, boolean authenticated) {
            this(username, displayName, role, roles, authenticated, ACTOR_USER, null, List.of(), null, 0L);
        }

        public Principal(
                String username,
                String displayName,
                String role,
                List<String> roles,
                boolean authenticated,
                String actorType,
                String agentId,
                List<String> scopes,
                String jti,
                long tokenVersion
        ) {
            this(
                    username,
                    displayName,
                    role,
                    roles,
                    authenticated,
                    actorType,
                    agentId,
                    scopes,
                    jti,
                    tokenVersion,
                    false,
                    resolveDefaultPermissionsForPrincipal(actorType, role, roles),
                    DEFAULT_TENANT_ID
            );
        }

        public Principal(
                String username,
                String displayName,
                String role,
                List<String> roles,
                boolean authenticated,
                String actorType,
                String agentId,
                List<String> scopes,
                String jti,
                long tokenVersion,
                boolean superAdmin,
                List<String> permissions
        ) {
            this(
                    username,
                    displayName,
                    role,
                    roles,
                    authenticated,
                    actorType,
                    agentId,
                    scopes,
                    jti,
                    tokenVersion,
                    superAdmin,
                    permissions,
                    DEFAULT_TENANT_ID
            );
        }

        public Principal {
            roles = roles == null ? List.of() : List.copyOf(roles);
            actorType = (actorType == null || actorType.isBlank()) ? ACTOR_USER : actorType;
            scopes = scopes == null ? List.of() : List.copyOf(scopes);
            permissions = permissions == null ? List.of() : List.copyOf(permissions);
            tenantId = normalizeTenantId(tenantId);
        }

        public boolean isAgent() {
            return ACTOR_AGENT.equals(actorType);
        }

        public boolean hasRole(String targetRole) {
            if (targetRole == null || targetRole.isBlank()) return false;
            String upper = targetRole.trim().toUpperCase(Locale.ROOT);
            if (upper.equals(role == null ? "" : role.trim().toUpperCase(Locale.ROOT))) {
                return true;
            }
            for (String r : roles) {
                if (r != null && upper.equals(r.trim().toUpperCase(Locale.ROOT))) {
                    return true;
                }
            }
            return false;
        }

        public boolean hasPermission(String permission) {
            if (superAdmin) {
                return true;
            }
            if (permission == null || permission.isBlank()) {
                return false;
            }
            return permissions.contains(permission.trim().toUpperCase(Locale.ROOT));
        }

        public boolean isPureDemo() {
            if (superAdmin || isAgent()) {
                return false;
            }
            boolean hasDemoRole = ROLE_DEMO.equalsIgnoreCase(role) || hasRole(ROLE_DEMO);
            if (!hasDemoRole) {
                return false;
            }
            for (String r : roles) {
                if (r != null && !ROLE_DEMO.equalsIgnoreCase(r.trim())) {
                    return false;
                }
            }
            return !hasPermission(PERM_PLAN_WRITE)
                    && !hasPermission(PERM_EXECUTION_WRITE)
                    && !hasPermission(PERM_QUALITY_WRITE)
                    && !hasPermission(PERM_WAREHOUSE_WRITE)
                    && !hasPermission(PERM_ADMIN_SECURITY);
        }
    }

    private static List<String> resolveDefaultPermissionsForPrincipal(String actorType, String role, List<String> roles) {
        if (ACTOR_AGENT.equalsIgnoreCase(actorType)) {
            return List.of();
        }
        List<String> normalized = normalizeRoles(role, roles);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return resolveEffectivePermissions(false, normalized, null);
    }

    public static List<String> defaultPermissionsForRole(String role) {
        if (role == null || role.isBlank()) {
            return List.of();
        }
        return switch (role.trim().toUpperCase(Locale.ROOT)) {
            case ROLE_ADMIN -> ALL_PERMISSIONS;
            case ROLE_PLANNER -> List.of(PERM_READ_ONLY, PERM_PLAN_WRITE, PERM_EXECUTION_WRITE);
            case ROLE_OPERATOR -> List.of(PERM_READ_ONLY, PERM_EXECUTION_WRITE);
            case ROLE_INSPECTOR -> List.of(PERM_READ_ONLY, PERM_QUALITY_WRITE);
            case ROLE_WAREHOUSE -> List.of(PERM_READ_ONLY, PERM_WAREHOUSE_WRITE);
            case ROLE_DEMO -> List.of(PERM_READ_ONLY);
            default -> List.of();
        };
    }

    public static List<String> normalizeRoles(String primaryRole, List<String> extraRoles) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (primaryRole != null && !primaryRole.isBlank()) {
            String upper = primaryRole.trim().toUpperCase(Locale.ROOT);
            if (ALL_ROLES.contains(upper)) {
                set.add(upper);
            }
        }
        if (extraRoles != null) {
            for (String r : extraRoles) {
                if (r == null || r.isBlank()) continue;
                String upper = r.trim().toUpperCase(Locale.ROOT);
                if (ALL_ROLES.contains(upper)) {
                    set.add(upper);
                }
            }
        }
        return List.copyOf(set);
    }

    public static List<String> sanitizeCustomPermissions(List<String> customPermissions) {
        if (customPermissions == null) {
            return null;
        }
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        selected.add(PERM_READ_ONLY);
        for (String p : customPermissions) {
            if (p == null || p.isBlank()) continue;
            String upper = p.trim().toUpperCase(Locale.ROOT);
            if (ALL_PERMISSION_SET.contains(upper)) {
                selected.add(upper);
            } else {
                throw new IllegalArgumentException("不支持的权限能力域：" + p);
            }
        }
        List<String> ordered = new ArrayList<>();
        for (String perm : ALL_PERMISSIONS) {
            if (selected.contains(perm)) {
                ordered.add(perm);
            }
        }
        return List.copyOf(ordered);
    }

    public static List<String> resolveEffectivePermissions(
            boolean superAdmin,
            List<String> roles,
            List<String> customPermissions
    ) {
        if (superAdmin) {
            return ALL_PERMISSIONS;
        }
        if (customPermissions != null) {
            LinkedHashSet<String> custom = new LinkedHashSet<>();
            custom.add(PERM_READ_ONLY);
            for (String p : customPermissions) {
                if (p != null && ALL_PERMISSION_SET.contains(p.trim().toUpperCase(Locale.ROOT))) {
                    custom.add(p.trim().toUpperCase(Locale.ROOT));
                }
            }
            List<String> ordered = new ArrayList<>();
            for (String perm : ALL_PERMISSIONS) {
                if (custom.contains(perm)) {
                    ordered.add(perm);
                }
            }
            return List.copyOf(ordered);
        }
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        if (roles != null) {
            for (String r : roles) {
                merged.addAll(defaultPermissionsForRole(r));
            }
        }
        List<String> ordered = new ArrayList<>();
        for (String perm : ALL_PERMISSIONS) {
            if (merged.contains(perm)) {
                ordered.add(perm);
            }
        }
        return List.copyOf(ordered);
    }

    private static final ThreadLocal<Principal> HOLDER = new ThreadLocal<>();

    private AuthContext() {}

    public static void set(Principal principal) {
        if (principal == null) {
            HOLDER.remove();
        } else {
            HOLDER.set(principal);
        }
    }

    public static Principal current() {
        return HOLDER.get();
    }

    public static String username() {
        Principal principal = HOLDER.get();
        return principal == null ? null : principal.username();
    }

    public static String normalizeTenantId(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_TENANT_ID;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!VALID_TENANT_ID.matcher(normalized).matches()) {
            throw new IllegalArgumentException("非法的租户工作区标识：" + raw);
        }
        return normalized;
    }

    public static String role() {
        Principal principal = HOLDER.get();
        return principal == null ? null : principal.role();
    }

    public static String tenantId() {
        Principal principal = HOLDER.get();
        if (principal == null || principal.tenantId() == null || principal.tenantId().isBlank()) {
            return DEFAULT_TENANT_ID;
        }
        return principal.tenantId();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
