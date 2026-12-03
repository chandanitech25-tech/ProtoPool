package com.protopool.health.service;

import com.protopool.health.dto.HealthStatusResponse;
import com.protopool.health.dto.HealthStatusResponse.DatabaseHealth;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * Verifies live backend runtime health, JVM metadata, and database connectivity.
 */
@Service
public class HealthService {

    private static final List<String> MODULAR_MONOLITH_MODULES = List.of(
            "common (API envelope & global exception handling)",
            "config (Spring Security & Web/CORS configuration)",
            "health (Runtime & database diagnostics)",
            "auth [Phase 2 - JWT & RBAC]",
            "equipment [Phase 3 - Marketplace & QR inventory]",
            "booking [Phase 4 - Concurrency-safe scheduling & waitlist]",
            "planner [Phase 5 - Smart Project Builder, COA & Budget Optimizer]",
            "analytics [Phase 6 - Business intelligence & Python forecasting bridge]"
    );

    private final DataSource dataSource;
    private final Environment environment;
    private final String appVersion;

    public HealthService(
            DataSource dataSource,
            Environment environment,
            @Value("${protopool.version:0.1.0-SNAPSHOT}") String appVersion
    ) {
        this.dataSource = dataSource;
        this.environment = environment;
        this.appVersion = appVersion;
    }

    public HealthStatusResponse checkHealth() {
        DatabaseHealth dbHealth = probeDatabase();
        String status = dbHealth.connected() ? "UP" : "DEGRADED";

        String[] profiles = environment.getActiveProfiles();
        String activeProfile = profiles.length == 0
                ? "default"
                : String.join(", ", Arrays.asList(profiles));

        return new HealthStatusResponse(
                status,
                "ProtoPool",
                "Don't buy innovation. Share it.",
                appVersion,
                System.getProperty("java.version"),
                activeProfile,
                dbHealth,
                MODULAR_MONOLITH_MODULES,
                Instant.now()
        );
    }

    private DatabaseHealth probeDatabase() {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT 1");
             ResultSet resultSet = statement.executeQuery()) {

            if (resultSet.next()) {
                DatabaseMetaData meta = connection.getMetaData();
                return new DatabaseHealth(
                        true,
                        meta.getDatabaseProductName(),
                        meta.getDatabaseProductVersion(),
                        "Database connection verified via SELECT 1"
                );
            }
            return new DatabaseHealth(false, "Unknown", "N/A", "Probe query returned no rows");
        } catch (Exception ex) {
            return new DatabaseHealth(
                    false,
                    "Unavailable",
                    "N/A",
                    "Database probe failed: " + ex.getClass().getSimpleName()
            );
        }
    }
}
