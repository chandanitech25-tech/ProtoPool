package com.protopool.auth.service;

import com.protopool.user.model.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;

/**
 * Generates and validates HMAC-SHA256 JWT tokens for stateless authentication.
 */
@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    private static final int MIN_SECRET_BYTES = 32;

    private final SecretKey signingKey;
    private final long expirationMs;

    public JwtService(
            @Value("${protopool.security.jwt.secret:}") String configuredSecret,
            @Value("${protopool.security.jwt.expiration-ms:3600000}") long expirationMs,
            Environment environment
    ) {
        this.expirationMs = expirationMs;
        this.signingKey = resolveSigningKey(configuredSecret, environment);
    }

    private SecretKey resolveSigningKey(String configuredSecret, Environment environment) {
        if (configuredSecret != null && !configuredSecret.isBlank()) {
            byte[] keyBytes = configuredSecret.getBytes(StandardCharsets.UTF_8);
            if (keyBytes.length < MIN_SECRET_BYTES) {
                throw new IllegalStateException(
                        "JWT_SECRET must be at least 32 bytes (256 bits) long for HS256 security"
                );
            }
            return Keys.hmacShaKeyFor(keyBytes);
        }

        boolean devOrTest = Arrays.stream(environment.getActiveProfiles())
                .anyMatch(profile -> "dev".equalsIgnoreCase(profile) || "test".equalsIgnoreCase(profile));

        if (!devOrTest) {
            throw new IllegalStateException(
                    "JWT_SECRET environment variable is required outside dev/test profiles"
            );
        }

        byte[] ephemeral = new byte[48];
        new SecureRandom().nextBytes(ephemeral);
        log.warn("JWT_SECRET not set in dev/test profile; using ephemeral in-memory signing key for this run");
        return Keys.hmacShaKeyFor(ephemeral);
    }

    public String generateToken(User user) {
        Instant now = Instant.now();
        Instant expiry = now.plusMillis(expirationMs);

        return Jwts.builder()
                .subject(user.getEmail())
                .claim("uid", user.getId())
                .claim("role", user.getRole().name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(signingKey)
                .compact();
    }

    public Claims parseClaims(String token) {
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public String extractEmail(String token) {
        return parseClaims(token).getSubject();
    }

    public boolean isTokenValid(String token) {
        try {
            Claims claims = parseClaims(token);
            return claims.getSubject() != null
                    && claims.getExpiration() != null
                    && claims.getExpiration().after(new Date());
        } catch (JwtException | IllegalArgumentException ex) {
            return false;
        }
    }

    public long getExpirationMs() {
        return expirationMs;
    }
}
