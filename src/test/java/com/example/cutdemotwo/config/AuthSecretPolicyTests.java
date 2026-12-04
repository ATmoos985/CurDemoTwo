package com.example.cutdemotwo.config;

import org.junit.jupiter.api.Test;

import java.time.Clock;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 {@link AuthService} 显式强密钥启动期 fail-fast 守卫策略。
 */
class AuthSecretPolicyTests {

    @Test
    void disabledAuthAllowsEmptySecretEvenWhenExplicitSecretIsRequired() {
        assertDoesNotThrow(() -> new AuthService(
                false, "", "", 12, Clock.systemUTC(), new InMemorySecurityCredentialStore(), true));
    }

    @Test
    void enabledAuthWithRequireExplicitSecretRejectsMissingOrShortSecrets() {
        assertThrows(IllegalStateException.class, () -> new AuthService(
                true, "", "", 12, Clock.systemUTC(), new InMemorySecurityCredentialStore(), true));
        assertThrows(IllegalStateException.class, () -> new AuthService(
                true, "   short-15-chars ", "", 12, Clock.systemUTC(), new InMemorySecurityCredentialStore(), true));
    }

    @Test
    void enabledAuthWithRequireExplicitSecretAcceptsStrongSecretAndAuthenticates() {
        AuthService service = assertDoesNotThrow(() -> new AuthService(
                true, "0123456789abcdef", "", 12, Clock.systemUTC(), new InMemorySecurityCredentialStore(), true));
        assertTrue(service.authenticate("admin", "admin123").isPresent());
    }

    @Test
    void legacySixArgConstructorDefaultsToNonStrictForLocalDevCompatibility() {
        AuthService service = assertDoesNotThrow(() -> new AuthService(
                true, "", "", 12, Clock.systemUTC(), new InMemorySecurityCredentialStore()));
        assertTrue(service.authenticate("admin", "admin123").isPresent());
    }
}
