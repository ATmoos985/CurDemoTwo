package com.example.cutdemotwo.controller;

import com.example.cutdemotwo.config.AuthContext;
import com.example.cutdemotwo.config.OperationAuditService;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

/**
 * {@code controller} 层共享请求解码与审计辅助工具。
 */
final class ControllerSupport {
    private ControllerSupport() {}

    static byte[] readBoundedBytes(InputStream input, int maxBytes, String tooLargeMessage) throws IOException {
        byte[] bytes = input.readNBytes(maxBytes + 1);
        if (bytes.length > maxBytes) {
            throw new IllegalArgumentException(tooLargeMessage);
        }
        return bytes;
    }

    static <T> T decodeStream(
            JsonMapper mapper, InputStream input, int maxBytes, Class<T> type,
            String tooLargeMessage, String invalidMessage
    ) {
        try {
            byte[] bytes = readBoundedBytes(input, maxBytes, tooLargeMessage);
            return mapper.readValue(bytes, type);
        } catch (IOException | JacksonException error) {
            throw new IllegalArgumentException(invalidMessage);
        }
    }

    static <T> T decodeString(JsonMapper mapper, String body, Class<T> type, String invalidMessage) {
        try {
            return mapper.readValue(body, type);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(invalidMessage);
        }
    }

    static String clientIp(HttpServletRequest request) {
        return request == null ? null : request.getRemoteAddr();
    }

    static void recordAudit(
            OperationAuditService auditService,
            AuthContext.Principal principal,
            String action,
            String targetType,
            String targetId,
            String method,
            String path,
            String outcome,
            int status,
            HttpServletRequest request,
            Map<String, Object> detail
    ) {
        if (auditService != null) {
            auditService.record(principal, action, targetType, targetId, method, path, outcome, status, clientIp(request), detail);
        }
    }

    static void recordRawAudit(
            OperationAuditService auditService,
            String actor,
            String role,
            String action,
            String targetType,
            String targetId,
            String method,
            String path,
            String outcome,
            int status,
            HttpServletRequest request,
            Map<String, Object> detail,
            String tenantId
    ) {
        if (auditService != null) {
            auditService.recordRaw(actor, AuthContext.ACTOR_USER, role, null, action, targetType, targetId,
                    method, path, outcome, status, clientIp(request), detail, tenantId);
        }
    }
}
