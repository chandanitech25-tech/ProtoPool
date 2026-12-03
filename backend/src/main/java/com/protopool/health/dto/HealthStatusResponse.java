package com.protopool.health.dto;

import java.time.Instant;
import java.util.List;

/**
 * Diagnostics payload returned by {@code GET /api/v1/health}.
 */
public record HealthStatusResponse(
        String status,
        String application,
        String tagline,
        String version,
        String javaVersion,
        String activeProfile,
        DatabaseHealth database,
        List<String> architectureModules,
        Instant timestamp
) {
    public record DatabaseHealth(
            boolean connected,
            String engine,
            String productVersion,
            String detail
    ) {
    }
}
