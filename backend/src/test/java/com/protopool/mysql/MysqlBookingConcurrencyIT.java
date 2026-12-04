package com.protopool.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real-MySQL InnoDB concurrency and lifecycle verification for Phase 5C booking approval,
 * cancellation, capacity release, and overdue pending expiry.
 * Cleans up strictly its own smoke-bconc-* test records.
 */
class MysqlBookingConcurrencyIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Test
    void mysqlInnoDbPreventsDoubleBookingAcrossConcurrentApprovalsCancelsAndExpiry() throws Exception {
        String url = System.getenv("DB_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://(localhost|127\\.0\\.0\\.1)(:[0-9]+)?/protopool(\\?.*)?"),
                "Set DB_URL to the dedicated local protopool database");
        assertEquals("protopool_app", System.getenv("DB_USERNAME"));
        String dbPass = System.getenv("DB_PASSWORD");
        assertFalse(dbPass == null || dbPass.isBlank(), "Set DB_PASSWORD privately");
        assertTrue(System.getenv().getOrDefault("JWT_SECRET", "").getBytes(StandardCharsets.UTF_8).length >= 32,
                "Set a stable JWT_SECRET of at least 32 bytes");

        String tag = UUID.randomUUID().toString().substring(0, 8);
        String adminEmail = "smoke-bconc-admin-" + tag + "@example.test";
        String ownerEmail = "smoke-bconc-owner-" + tag + "@example.test";
        List<String> studentEmails = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            studentEmails.add("smoke-bconc-st" + i + "-" + tag + "@example.test");
        }
        String password = UUID.randomUUID().toString();
        List<Long> createdEqIds = new ArrayList<>();

        try (Connection db = DriverManager.getConnection(url, "protopool_app", dbPass)) {
            try (Server server = new Server(adminEmail, password)) {
                Client owner = new Client(server.origin);
                owner.register(ownerEmail, password, "OWNER");
                long verifId = owner.call("POST", "/api/v1/users/me/verification-requests",
                        Map.of("organizationName", "Smoke Booking Lab " + tag,
                                "justificationNotes", "Real MySQL booking concurrency test"),
                        201).get("id").asLong();

                Client admin = new Client(server.origin);
                admin.login(adminEmail, password);
                admin.call("POST", "/api/v1/admin/verification-requests/" + verifId + "/approve",
                        Map.of("remarks", "Approved for booking concurrency test"), 200);

                List<Client> students = new ArrayList<>();
                for (String stEmail : studentEmails) {
                    Client st = new Client(server.origin);
                    st.register(stEmail, password, "STUDENT");
                    students.add(st);
                }

                long categoryId = owner.call("GET", "/api/v1/categories", null, 200).at("/0/id").asLong();
                long eqId = owner.call("POST", "/api/v1/owner/equipment", Map.of(
                        "name", "Smoke Booking Conc Gear " + tag,
                        "categoryId", categoryId,
                        "description", "MySQL InnoDB concurrent booking test listing.",
                        "location", "Lab M-1",
                        "quantity", 2,
                        "condition", "GOOD",
                        "dailyRate", 120.00,
                        "deposit", 300.00
                ), 201).get("id").asLong();
                createdEqIds.add(eqId);

                LocalDate today = LocalDate.now(IST);
                LocalDate start = today.plusDays(5);
                LocalDate end = today.plusDays(8);

                List<Long> bookingIds = new ArrayList<>();
                for (Client st : students) {
                    long bId = st.call("POST", "/api/v1/bookings", Map.of(
                            "equipmentId", eqId,
                            "startDate", start.toString(),
                            "endDate", end.toString(),
                            "requestedQuantity", 1,
                            "purposeNotes", "Concurrent MySQL check"
                    ), 201).get("id").asLong();
                    bookingIds.add(bId);
                }

                // 1. Concurrent overlapping approvals on real MySQL -> strictly 2 OK (200), 2 Conflict (409)
                List<Integer> approveCodes = runConcurrent(4, idx -> {
                    Client c = new Client(server.origin);
                    c.login(ownerEmail, password);
                    return c.send("POST", "/api/v1/owner/bookings/" + bookingIds.get(idx) + "/approve", Map.of())
                            .statusCode();
                });
                assertEquals(2, approveCodes.stream().filter(c -> c == 200).count(), "Exactly 2 must confirm on MySQL");
                assertEquals(2, approveCodes.stream().filter(c -> c == 409).count(), "Exactly 2 must reject with 409");

                int confirmedIdx = -1;
                int pendingIdx = -1;
                for (int i = 0; i < 4; i++) {
                    String status = owner.call("GET", "/api/v1/bookings/" + bookingIds.get(i), null, 200)
                            .get("status").asText();
                    if ("CONFIRMED".equals(status) && confirmedIdx == -1) {
                        confirmedIdx = i;
                    } else if ("PENDING".equals(status) && pendingIdx == -1) {
                        pendingIdx = i;
                    }
                }
                assertTrue(confirmedIdx >= 0 && pendingIdx >= 0);

                // 2. Cancel one confirmed booking (plus idempotent retry), freeing slot for waiting pending request
                Client cancellingStudent = students.get(confirmedIdx);
                cancellingStudent.call("POST", "/api/v1/bookings/" + bookingIds.get(confirmedIdx) + "/cancel",
                        Map.of("reason", "Freed for teammate"), 200);
                cancellingStudent.call("POST", "/api/v1/bookings/" + bookingIds.get(confirmedIdx) + "/cancel",
                        Map.of("reason", "Idempotent retry"), 200);

                JsonNode promoted = owner.call("POST", "/api/v1/owner/bookings/" + bookingIds.get(pendingIdx) + "/approve",
                        Map.of(), 200);
                assertEquals("CONFIRMED", promoted.get("status").asText());

                // 3. Concurrent approval vs cancellation race on a separate window [D+15, D+18)
                long raceBookingId = students.get(0).call("POST", "/api/v1/bookings", Map.of(
                        "equipmentId", eqId,
                        "startDate", today.plusDays(15).toString(),
                        "endDate", today.plusDays(18).toString(),
                        "requestedQuantity", 1
                ), 201).get("id").asLong();

                List<Integer> raceCodes = runConcurrent(2, idx -> {
                    if (idx == 0) {
                        Client o = new Client(server.origin);
                        o.login(ownerEmail, password);
                        return o.send("POST", "/api/v1/owner/bookings/" + raceBookingId + "/approve", Map.of()).statusCode();
                    } else {
                        Client s = new Client(server.origin);
                        s.login(studentEmails.get(0), password);
                        return s.send("POST", "/api/v1/bookings/" + raceBookingId + "/cancel", Map.of()).statusCode();
                    }
                });
                assertEquals(200, raceCodes.get(1));
                assertTrue(raceCodes.get(0) == 200 || raceCodes.get(0) == 400);
                assertEquals("CANCELLED", owner.call("GET", "/api/v1/bookings/" + raceBookingId, null, 200)
                        .get("status").asText());

                // 4. Expired pending booking cannot be confirmed & admin expiry sweep transitions it on MySQL
                long expBookingId = students.get(1).call("POST", "/api/v1/bookings", Map.of(
                        "equipmentId", eqId,
                        "startDate", today.plusDays(22).toString(),
                        "endDate", today.plusDays(24).toString(),
                        "requestedQuantity", 1
                ), 201).get("id").asLong();

                try (PreparedStatement ps = db.prepareStatement(
                        "UPDATE bookings SET expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 2 HOUR) WHERE id = ?")) {
                    ps.setLong(1, expBookingId);
                    ps.executeUpdate();
                }

                assertEquals(409, owner.send("POST", "/api/v1/owner/bookings/" + expBookingId + "/approve", Map.of())
                        .statusCode());
                JsonNode sweep = admin.call("POST", "/api/v1/admin/bookings/expire-pending", Map.of(), 200);
                assertTrue(sweep.get("expiredCount").asInt() >= 1);
                assertEquals("EXPIRED", students.get(1).call("GET", "/api/v1/bookings/" + expBookingId, null, 200)
                        .get("status").asText());
            } finally {
                List<String> allEmails = new ArrayList<>(studentEmails);
                allEmails.add(ownerEmail);
                allEmails.add(adminEmail);
                cleanupTestData(db, createdEqIds, allEmails);
            }
        }
    }

    private static List<Integer> runConcurrent(int threads, IntStatusTask task) throws Exception {
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Integer>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                Callable<Integer> worker = () -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    try {
                        return task.run(idx);
                    } finally {
                        done.countDown();
                    }
                };
                futures.add(pool.submit(worker));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            assertTrue(done.await(30, TimeUnit.SECONDS));
            List<Integer> codes = new ArrayList<>(threads);
            for (Future<Integer> f : futures) {
                codes.add(f.get(10, TimeUnit.SECONDS));
            }
            return codes;
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private static void cleanupTestData(Connection db, List<Long> equipmentIds, List<String> userEmails)
            throws Exception {
        db.setAutoCommit(false);
        try {
            for (Long eqId : equipmentIds) {
                deleteByLong(db, "DELETE FROM booking_items WHERE equipment_id = ?", eqId);
                deleteByLong(db, "DELETE FROM bookings WHERE equipment_id = ?", eqId);
                deleteByLong(db, "DELETE FROM maintenance_records WHERE equipment_id = ?", eqId);
                deleteByLong(db, "DELETE FROM inventory_movements WHERE equipment_id = ?", eqId);
                deleteByLong(db, "DELETE FROM equipment_assets WHERE equipment_id = ?", eqId);
                deleteByLong(db, "DELETE FROM equipment_inventory WHERE equipment_id = ?", eqId);
                deleteByLong(db, "DELETE FROM equipment_wishlist WHERE equipment_id = ?", eqId);
                deleteByLong(db, "DELETE FROM equipment_specifications WHERE equipment_id = ?", eqId);
                deleteByLong(db, "DELETE FROM equipment_listings WHERE id = ?", eqId);
            }
            for (String email : userEmails) {
                try (PreparedStatement ps = db.prepareStatement(
                        "UPDATE users SET verified_by_user_id = NULL WHERE email = ?")) {
                    ps.setString(1, email);
                    ps.executeUpdate();
                }
            }
            for (String email : userEmails) {
                try (PreparedStatement ps = db.prepareStatement(
                        "DELETE FROM verification_requests WHERE user_id IN (SELECT id FROM users WHERE email = ?) " +
                        "OR reviewed_by_user_id IN (SELECT id FROM users WHERE email = ?)")) {
                    ps.setString(1, email);
                    ps.setString(2, email);
                    ps.executeUpdate();
                }
            }
            for (int i = userEmails.size() - 1; i >= 0; i--) {
                try (PreparedStatement ps = db.prepareStatement("DELETE FROM users WHERE email = ?")) {
                    ps.setString(1, userEmails.get(i));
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

    private static void deleteByLong(Connection db, String sql, long id) throws Exception {
        try (PreparedStatement ps = db.prepareStatement(sql)) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    @FunctionalInterface
    private interface IntStatusTask {
        int run(int index) throws Exception;
    }
}
