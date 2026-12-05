package com.example.cutdemotwo.contracts.tenant;

import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 多租户上下文（纯 JDK、零框架依赖）：
 * 通过 {@link ThreadLocal} 在请求/任务线程内透传当前生效的 {@code tenantId}，
 * 未设置或为空时统一回退至 {@link #DEFAULT_TENANT_ID}（{@code "default"}）。
 */
public final class TenantContext {
    public static final String DEFAULT_TENANT_ID = "default";

    private static final Pattern TENANT_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,62}$");
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private TenantContext() {}

    /**
     * 规范化并校验租户标识：
     * {@code null} 或空白字符串归一为 {@link #DEFAULT_TENANT_ID}；
     * 其余值去首尾空白并转小写后须满足 {@code ^[a-z0-9][a-z0-9_-]{0,62}$}，否则抛出 {@link IllegalArgumentException}。
     */
    public static String normalizeTenantId(String raw) {
        if (raw == null) {
            return DEFAULT_TENANT_ID;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return DEFAULT_TENANT_ID;
        }
        if (!TENANT_ID_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                    "无效的租户标识（仅允许 1-63 位小写字母、数字、连字符或下划线，且以字母或数字开头）: " + raw
            );
        }
        return normalized;
    }

    public static boolean isDefault(String tenantId) {
        return DEFAULT_TENANT_ID.equals(normalizeTenantId(tenantId));
    }

    public static String currentTenantId() {
        String tenantId = CURRENT.get();
        return tenantId == null ? DEFAULT_TENANT_ID : tenantId;
    }

    public static void setCurrentTenantId(String tenantId) {
        String normalized = normalizeTenantId(tenantId);
        if (DEFAULT_TENANT_ID.equals(normalized)) {
            CURRENT.remove();
        } else {
            CURRENT.set(normalized);
        }
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static <T> T withTenant(String tenantId, Supplier<T> action) {
        Objects.requireNonNull(action, "action");
        String previous = CURRENT.get();
        setCurrentTenantId(tenantId);
        try {
            return action.get();
        } finally {
            restore(previous);
        }
    }

    public static void runWithTenant(String tenantId, Runnable action) {
        Objects.requireNonNull(action, "action");
        String previous = CURRENT.get();
        setCurrentTenantId(tenantId);
        try {
            action.run();
        } finally {
            restore(previous);
        }
    }

    private static void restore(String previous) {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }
}
