package com.protopool.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import com.protopool.mysql.MysqlPersistenceIT.Client;
import com.protopool.mysql.MysqlPersistenceIT.Server;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real-MySQL InnoDB custody persistence and concurrency verification for Phase 5G QR tokens,
 * serialized asset issue/return, damaged return maintenance automation, and replay safety.
 * Requires V006__equipment_custody_and_qr.sql applied to local protopool DB.
 */
class MysqlCustodyPersistenceAndConcurrencyIT {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Test
    void mysqlCustodyPersistsQrHandoversAssetsDamagedMaintenanceAndPreventsConcurrentReplay() throws Exception {
        String url = System.getenv("DB_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://(localhost|127\\.0\\.0\\.1)(:[0-9]+)?/protopool(\\?.*)?"),
                "Set DB_URL to the dedicated local protopool database");
        assertEquals("protopool_app", System.getenv("DB_USERNAME"));
        String dbPass = System.getenv("DB_PASSWORD");
        assertFalse(dbPass == null || dbPass.isBlank(), "Set DB_PASSWORD privately");
        assertTrue(System.getenv().getOrDefault("JWT_SECRET", "").getBytes(StandardCharsets.UTF_8).length >= 32,
                "Set a stable JWT_SECRET of at least 32 bytes");

        String tag = UUID.randomUUID().toString().substring(0, 8);
        String adminEmail = "smoke-qr-admin-" + tag + "@example.test";
        String ownerEmail = "smoke-qr-owner-" + tag + "@example.test";
        String studentEmail = "smoke-qr-st-" + tag + "@example.test";
        String password = UUID.randomUUID().toString();
        List<Long> createdEqIds = new ArrayList<>();

        try (Connection db = DriverManager.getConnection(url, "protopool_app", dbPass)) {
            long eqId;
            long assetId;
            long bookingId;

            try (Server server = new Server(adminEmail, password)) {
                Client owner = new Client(server.origin);
                owner.register(ownerEmail, password, "OWNER");
                long verifId = owner.call("POST", "/api/v1/users/me/verification-requests",
                        Map.of("organizationName", "Smoke Custody Lab " + tag,
                                "justificationNotes", "Real MySQL Phase 5G custody verification"),
                        201).get("id").asLong();

                Client admin = new Client(server.origin);
                admin.login(adminEmail, password);
                admin.call("POST", "/api/v1/admin/verification-requests/" + verifId + "/approve",
                        Map.of("remarks", "Approved for custody IT"), 200);

                Client student = new Client(server.origin);
                student.register(studentEmail, password, "STUDENT");

                long catId = owner.call("GET", "/api/v1/categories", null, 200).at("/0/id").asLong();
                eqId = owner.call("POST", "/api/v1/owner/equipment", Map.of(
                        "name", "Smoke Custody Lidar " + tag,
                        "categoryId", catId,
                        "description", "MySQL custody IT serialized unit.",
                        "location", "Lab QR-1",
                        "quantity", 1,
                        "condition", "GOOD",
                        "dailyRate", 200.00,
                        "deposit", 400.00
                ), 201).get("id").asLong();
                createdEqIds.add(eqId);

                assetId = owner.call("POST", "/api/v1/owner/inventory/" + eqId + "/assets", Map.of(
                        "assetCode", "SMQR-" + tag.toUpperCase(),
                        "condition", "GOOD",
                        "allocateFromExistingStock", true
                ), 201).get("id").asLong();

                LocalDate today = LocalDate.now(IST);
                bookingId = student.call("POST", "/api/v1/bookings", Map.of(
                        "equipmentId", eqId,
                        "startDate", today.toString(),
                        "endDate", today.plusDays(2).toString(),
                        "requestedQuantity", 1
                ), 201).get("id").asLong();

                owner.call("POST", "/api/v1/owner/bookings/" + bookingId + "/approve", Map.of(), 200);

                String pickupToken = student.call("POST",
                        "/api/v1/bookings/" + bookingId + "/pickup-token", Map.of(), 200).get("token").asText();

                // Ensure CSRF cookie is primed before parallel calls
                owner.call("GET", "/api/v1/auth/csrf", null, 200);
                // Concurrent issue race across 4 threads using the exact same pickup token -> only 1 succeeds
                ExecutorService pool = Executors.newFixedThreadPool(4);
                CountDownLatch ready = new CountDownLatch(4);
                CountDownLatch go = new CountDownLatch(1);
                List<Future<Integer>> results = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    results.add(pool.submit(() -> {
                        ready.countDown();
                        go.await(5, TimeUnit.SECONDS);
                        return owner.send("POST", "/api/v1/owner/bookings/" + bookingId + "/issue", Map.of(
                                "token", pickupToken,
                                "assetIds", List.of(assetId),
                                "notes", "MySQL race issue"
                        )).statusCode();
                    }));
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                go.countDown();
                int wins = 0;
                for (Future<Integer> r : results) {
                    if (r.get(15, TimeUnit.SECONDS) == 200) wins++;
                }
                assertEquals(1, wins);
                pool.shutdownNow();

                // Return with DAMAGED condition -> auto-creates maintenance ticket
                String returnToken = student.call("POST",
                        "/api/v1/bookings/" + bookingId + "/return-token", Map.of(), 200).get("token").asText();
                JsonNode retBody = owner.call("POST", "/api/v1/owner/bookings/" + bookingId + "/return", Map.of(
                        "token", returnToken,
                        "condition", "DAMAGED",
                        "damagedQuantity", 1,
                        "inspectionNotes", "Enclosure cracked on return in MySQL smoke IT.",
                        "damageDetails", "Power board bent pin",
                        "createMaintenanceTicket", true
                ), 200);
                assertEquals("RETURNED", retBody.at("/booking/status").asText());
                assertTrue(retBody.at("/returnInspection/maintenanceRecordId").asLong() > 0);
            }

            // Fresh JVM restart confirms MySQL persistence of RETURNED booking, inspection & custody timeline
            try (Server restarted = new Server(adminEmail, password)) {
                Client owner = new Client(restarted.origin);
                owner.login(ownerEmail, password);
                JsonNode custody = owner.call("GET", "/api/v1/bookings/" + bookingId + "/custody", null, 200);
                assertEquals("RETURNED", custody.at("/booking/status").asText());
                assertEquals(1, custody.at("/assignedAssets").size());
                assertEquals("MAINTENANCE", custody.at("/assignedAssets/0/returnStatus").asText());
                assertTrue(custody.at("/custodyEvents").size() >= 4);
            } finally {
                cleanup(db, createdEqIds, List.of(adminEmail, ownerEmail, studentEmail));
            }
        }
    }

    private static void cleanup(Connection db, List<Long> eqIds, List<String> emails) throws Exception {
        db.setAutoCommit(false);
        try {
            for (Long eqId : eqIds) {
                delete(db, "DELETE FROM equipment_custody_events WHERE equipment_id = ?", eqId);
                delete(db, "DELETE FROM booking_return_inspections WHERE equipment_id = ?", eqId);
                delete(db, "DELETE FROM booking_asset_assignments WHERE equipment_id = ?", eqId);
                delete(db, "DELETE FROM booking_handover_tokens WHERE booking_id IN (SELECT id FROM bookings WHERE equipment_id = ?)", eqId);
                delete(db, "DELETE FROM booking_items WHERE equipment_id = ?", eqId);
                delete(db, "DELETE FROM bookings WHERE equipment_id = ?", eqId);
                delete(db, "DELETE FROM maintenance_records WHERE equipment_id = ?", eqId);
                delete(db, "DELETE FROM inventory_movements WHERE equipment_id = ?", eqId);
                delete(db, "DELETE FROM equipment_assets WHERE equipment_id = ?", eqId);
                delete(db, "DELETE FROM equipment_inventory WHERE equipment_id = ?", eqId);
                delete(db, "DELETE FROM equipment_listings WHERE id = ?", eqId);
            }
            for (String email : emails) {
                try (PreparedStatement ps = db.prepareStatement("UPDATE users SET verified_by_user_id = NULL WHERE email = ?")) {
                    ps.setString(1, email);
                    ps.executeUpdate();
                }
            }
            for (String email : emails) {
                try (PreparedStatement ps = db.prepareStatement(
                        "DELETE FROM verification_requests WHERE user_id IN (SELECT id FROM users WHERE email = ?) " +
                        "OR reviewed_by_user_id IN (SELECT id FROM users WHERE email = ?)")) {
                    ps.setString(1, email);
                    ps.setString(2, email);
                    ps.executeUpdate();
                }
            }
            for (int i = emails.size() - 1; i >= 0; i--) {
                try (PreparedStatement ps = db.prepareStatement("DELETE FROM users WHERE email = ?")) {
                    ps.setString(1, emails.get(i));
                    ps.executeUpdate();
                }
            }
            db.commit();
        } catch (Exception ex) {
            db.rollback();
            throw ex;
        } finally {
            db.setAutoCommit(true);
        }
    }

    private static void delete(Connection db, String sql, long id) throws Exception {
        try (PreparedStatement ps = db.prepareStatement(sql)) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }
}
