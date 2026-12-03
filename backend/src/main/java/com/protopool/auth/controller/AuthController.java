package com.protopool.auth.controller;

import com.protopool.auth.dto.AuthResponse;
import com.protopool.auth.dto.LoginRequest;
import com.protopool.auth.dto.RegisterRequest;
import com.protopool.auth.service.AuthService;
import com.protopool.auth.service.AuthService.AuthResult;
import com.protopool.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;

/**
 * Authentication REST endpoints issuing HttpOnly JWT cookies and CSRF initialization.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final String cookieName;
    private final boolean cookieSecure;
    private final String cookieSameSite;

    public AuthController(
            AuthService authService,
            @Value("${protopool.security.cookie.name:protopool_access_token}") String cookieName,
            @Value("${protopool.security.cookie.secure:false}") boolean cookieSecure,
            @Value("${protopool.security.cookie.same-site:Lax}") String cookieSameSite
    ) {
        this.authService = authService;
        this.cookieName = cookieName;
        this.cookieSecure = cookieSecure;
        this.cookieSameSite = cookieSameSite;
    }

    @GetMapping("/csrf")
    public ResponseEntity<ApiResponse<Map<String, String>>> csrf(CsrfToken csrfToken) {
        return ResponseEntity.ok(ApiResponse.ok(
                "CSRF cookie initialized",
                Map.of(
                        "headerName", csrfToken.getHeaderName(),
                        "parameterName", csrfToken.getParameterName(),
                        "token", csrfToken.getToken()
                )
        ));
    }

    @GetMapping("/session")
    public ResponseEntity<ApiResponse<Map<String, Object>>> session(Authentication authentication) {
        boolean signedIn = authentication != null
                && authentication.isAuthenticated()
                && !"anonymousUser".equals(authentication.getPrincipal());
        return ResponseEntity.ok(ApiResponse.ok(
                signedIn ? "Session active" : "Anonymous session",
                Map.of("authenticated", signedIn)
        ));
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<AuthResponse>> register(
            @Valid @RequestBody RegisterRequest request
    ) {
        AuthResult result = authService.register(request);
        ResponseCookie cookie = buildAuthCookie(result.token(), Duration.ofSeconds(result.expiresInSeconds()));

        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.ok(
                        "Account registered successfully",
                        new AuthResponse(result.user(), "HttpOnly-Cookie", result.expiresInSeconds())
                ));
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthResponse>> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthResult result = authService.login(request, httpRequest.getRemoteAddr());
        ResponseCookie cookie = buildAuthCookie(result.token(), Duration.ofSeconds(result.expiresInSeconds()));

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.ok(
                        "Signed in successfully",
                        new AuthResponse(result.user(), "HttpOnly-Cookie", result.expiresInSeconds())
                ));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout() {
        ResponseCookie cleared = buildAuthCookie("", Duration.ZERO);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cleared.toString())
                .body(ApiResponse.ok("Signed out successfully", null));
    }

    private ResponseCookie buildAuthCookie(String value, Duration maxAge) {
        return ResponseCookie.from(cookieName, value)
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite(cookieSameSite)
                .path("/")
                .maxAge(maxAge)
                .build();
    }
}
