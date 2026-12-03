package com.protopool.health.controller;

import com.protopool.common.api.ApiResponse;
import com.protopool.health.dto.HealthStatusResponse;
import com.protopool.health.service.HealthService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * REST endpoints for verifying backend availability and frontend-to-backend integration.
 */
@RestController
@RequestMapping("/api/v1/health")
public class HealthController {

    private final HealthService healthService;

    public HealthController(HealthService healthService) {
        this.healthService = healthService;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<HealthStatusResponse>> getHealth() {
        HealthStatusResponse health = healthService.checkHealth();
        boolean healthy = "UP".equals(health.status());
        HttpStatus httpStatus = healthy ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;

        return ResponseEntity.status(httpStatus)
                .body(ApiResponse.ok(
                        healthy ? "ProtoPool backend is healthy" : "ProtoPool backend is degraded",
                        health
                ));
    }

    @GetMapping("/ping")
    public ResponseEntity<ApiResponse<Map<String, Object>>> ping() {
        return ResponseEntity.ok(
                ApiResponse.ok(
                        "pong",
                        Map.of(
                                "service", "protopool-backend",
                                "status", "REACHABLE",
                                "timestamp", Instant.now()
                        )
                )
        );
    }
}
