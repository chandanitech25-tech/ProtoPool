package com.protopool.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import com.protopool.mysql.MysqlPersistenceIT.Client;
import com.protopool.mysql.MysqlPersistenceIT.Server;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real-MySQL InnoDB validation and persistence check for Phase 6 COA specs,
 * Project Plans, and Analytics endpoints under Hibernate ddl-auto=validate.
 * Requires V006__equipment_custody_and_qr.sql and V007__engineering_suite_and_specs.sql
 * applied to the local protopool database.
 */
class MysqlEngineeringAndAnalyticsIT {

    @Test
    void mysqlValidatesV007SchemaAndPersistsCoaSpecsAndProjectPlans() throws Exception {
        String url = System.getenv("DB_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://(localhost|127\\.0\\.0\\.1)(:[0-9]+)?/protopool(\\?.*)?"),
                "Set DB_URL to the dedicated local protopool database");
        assertEquals("protopool_app", System.getenv("DB_USERNAME"));
        String dbPass = System.getenv("DB_PASSWORD");
        assertFalse(dbPass == null || dbPass.isBlank(), "Set DB_PASSWORD privately");
        assertTrue(System.getenv().getOrDefault("JWT_SECRET", "").getBytes(StandardCharsets.UTF_8).length >= 32,
                "Set a stable JWT_SECRET of at least 32 bytes");

        String tag = UUID.randomUUID().toString().substring(0, 8);
        String adminEmail = "smoke-eng-admin-" + tag + "@example.test";
        String ownerEmail = "smoke-eng-owner-" + tag + "@example.test";
        String studentEmail = "smoke-eng-st-" + tag + "@example.test";
        String password = UUID.randomUUID().toString();
        Long createdEqId = null;

        try (Connection db = DriverManager.getConnection(url, "protopool_app", dbPass)) {
            try (Server server = new Server(adminEmail, password)) {
                Client owner = new Client(server.origin);
                owner.register(ownerEmail, password, "OWNER");
                long reqId = owner.call("POST", "/api/v1/users/me/verification-requests", Map.of(
                        "organizationName", "Engineering Lab " + tag,
                        "documentReference", "ENG-" + tag,
                        "justificationNotes", "Verified lab for Phase 6 smoke test."
                ), 201).get("id").asLong();

                Client admin = new Client(server.origin);
                admin.login(adminEmail, password);
                admin.call("POST", "/api/v1/admin/verification-requests/" + reqId + "/approve", Map.of("remarks", "Approved"), 200);

                Client student = new Client(server.origin);
                student.register(studentEmail, password, "STUDENT");

                long catId = owner.call("GET", "/api/v1/categories", null, 200).at("/0/id").asLong();

                createdEqId = owner.call("POST", "/api/v1/owner/equipment", Map.of(
                        "name", "Smoke Test Arduino " + tag,
                        "categoryId", catId,
                        "brand", "Arduino",
                        "model", "UNO R3",
                        "description", "MySQL Phase 6 COA validation item.",
                        "location", "Lab 6",
                        "quantity", 2,
                        "condition", "GOOD",
                        "dailyRate", 45.00,
                        "deposit", 300.00
                ), 201).get("id").asLong();

                owner.call("PUT", "/api/v1/owner/equipment/" + createdEqId + "/coa-specs", Map.of(
                        "controllerFamily", "ARDUINO_AVR",
                        "operatingVoltageV", 5.00,
                        "logicLevelV", 5.00,
                        "communicationInterfaces", "UART,I2C,SPI",
                        "gpioPinsAvailable", 14,
                        "referencePurchasePriceInr", 950.00
                ), 200);

                JsonNode plan = student.call("POST", "/api/v1/projects", Map.of(
                        "title", "Smoke Rover " + tag,
                        "projectCategory", "Autonomous Robotics",
                        "targetBudgetInr", 1500.00,
                        "rentalDays", 5,
                        "items", List.of(Map.of(
                                "componentSlot", "Main Controller",
                                "equipmentId", createdEqId,
                                "quantity", 1,
                                "requiredItem", true
                        ))
                ), 201);

                assertEquals(225.0, plan.get("estimatedRentalSubtotal").asDouble());
                JsonNode report = owner.call("GET", "/api/v1/owner/analytics/report", null, 200);
                assertTrue(report.get("summary").has("engineUsed"));
            } finally {
                if (createdEqId != null) {
                    try (PreparedStatement ps = db.prepareStatement("DELETE FROM equipment_specifications WHERE equipment_id = ?")) {
                        ps.setLong(1, createdEqId);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = db.prepareStatement("DELETE FROM equipment_inventory WHERE equipment_id = ?")) {
                        ps.setLong(1, createdEqId);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = db.prepareStatement("DELETE FROM equipment_listings WHERE id = ?")) {
                        ps.setLong(1, createdEqId);
                        ps.executeUpdate();
                    }
                }
                for (String email : new String[]{studentEmail, ownerEmail, adminEmail}) {
                    try (PreparedStatement ps = db.prepareStatement("DELETE FROM users WHERE email = ?")) {
                        ps.setString(1, email);
                        ps.executeUpdate();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }
}
