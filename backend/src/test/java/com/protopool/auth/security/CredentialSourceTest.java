package com.protopool.auth.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import jakarta.servlet.http.Cookie;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class CredentialSourceTest {
    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(mock(), mock(), "auth");

    @Test
    void cookieSessionsAlwaysRequireCsrfOnWrites() {
        var request = new MockHttpServletRequest();
        request.setCookies(new Cookie("auth", "test-cookie"));
        assertFalse(filter.isBearerOnlyRequest(request));
        request.addHeader("Authorization", "Bearer test-api-token");
        assertFalse(filter.isBearerOnlyRequest(request));
    }

    @Test
    void onlyAnExplicitNonblankBearerCredentialUsesBearerPolicy() {
        var request = new MockHttpServletRequest();
        assertFalse(filter.isBearerOnlyRequest(request));
        request.addHeader("Authorization", "Bearer ");
        assertFalse(filter.isBearerOnlyRequest(request));
        request.removeHeader("Authorization");
        request.addHeader("Authorization", "Bearer test-api-token");
        assertTrue(filter.isBearerOnlyRequest(request));
    }
}
