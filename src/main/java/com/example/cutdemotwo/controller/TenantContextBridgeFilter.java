package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.AuthService;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 租户上下文桥接过滤器（位于 {@code controller} 层以严格遵守 {@code config} 不依赖 {@code contracts} 的边界门禁）：
 * <ul>
 *   <li>认证启用时，仅采信经签名校验后的 {@link AuthContext#tenantId()}，绝不采信外部 {@code X-Tenant-Id} 请求头；</li>
 *   <li>本地免登模式（{@code cutdemo.auth.enabled=false}）下，若请求携带合法 {@code X-Tenant-Id} 则予以采信，否则回退 {@code "default"}；</li>
 *   <li>在 {@code finally} 中严格清理 {@link TenantContext}，防止线程复用跨租户串号。</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 11)
public class TenantContextBridgeFilter extends OncePerRequestFilter {
    public static final String TENANT_HEADER = "X-Tenant-Id";
    public static final String MDC_TENANT_KEY = "tenantId";

    private final AuthService authService;

    @Autowired
    public TenantContextBridgeFilter(AuthService authService) {
        this.authService = authService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String tenantId = resolveTenantId(request);
        String previousMdc = MDC.get(MDC_TENANT_KEY);
        TenantContext.setCurrentTenantId(tenantId);
        MDC.put(MDC_TENANT_KEY, tenantId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
            if (previousMdc == null) {
                MDC.remove(MDC_TENANT_KEY);
            } else {
                MDC.put(MDC_TENANT_KEY, previousMdc);
            }
        }
    }

    private String resolveTenantId(HttpServletRequest request) {
        if (authService != null && authService.isEnabled()) {
            return TenantContext.normalizeTenantId(AuthContext.tenantId());
        }
        String header = request == null ? null : request.getHeader(TENANT_HEADER);
        if (header != null && !header.isBlank()) {
            try {
                return TenantContext.normalizeTenantId(header);
            } catch (IllegalArgumentException ignored) {
                return TenantContext.DEFAULT_TENANT_ID;
            }
        }
        return TenantContext.normalizeTenantId(AuthContext.tenantId());
    }
}
