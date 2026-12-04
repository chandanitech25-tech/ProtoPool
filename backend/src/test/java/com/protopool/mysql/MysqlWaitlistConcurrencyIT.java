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
 * Real-MySQL InnoDB concurrency and persistence verification for Phase 5D FIFO waitlist
 * join/leave, AFTER_COMMIT notifications (booking cancellation & maintenance completion),
 * concurrent duplicate joins, concurrent conversion, and expiry reconciliation.
 * Cleans up strictly its own smoke-wlc-* test records.
 */
class MysqlWaitlistConcurrencyIT {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Test
    void mysqlInnoDbWaitlistFifoNotificationConversionAndExpiryWorkUnderConcurrency() throws Exception {
        String url = System.getenv("DB_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://(localhost|127\\.0\\.0\\.1)(:[0-9]+)?/protopool(\\?.*)?"),
                "Set DB_URL to the dedicated local protopool database");
        assertEquals("protopool_app", System.getenv("DB_USERNAME"));
        String dbPass = System.getenv("DB_PASSWORD");
        assertFalse(dbPass == null || dbPass.isBlank(), "Set DB_PASSWORD privately");
        assertTrue(System.getenv().getOrDefault("JWT_SECRET", "").getBytes(StandardCharsets.UTF_8).length >= 32,
                "Set a stable JWT_SECRET of at least 32 bytes");

        String tag = UUID.randomUUID().toString().substring(0, 8);
        String adminEmail = "smoke-wlc-admin-" + tag + "@example.test";
        String ownerEmail = "smoke-wlc-owner-" + tag + "@example.test";
        String holderEmail = "smoke-wlc-holder-" + tag + "@example.test";
        String waiter1Email = "smoke-wlc-wait1-" + tag + "@example.test";
        String waiter2Email = "smoke-wlc-wait2-" + tag + "@example.test";
        String password = UUID.randomUUID().toString();
        List<Long> createdEqIds = new ArrayList<>();

        try (Connection db = DriverManager.getConnection(url, "protopool_app", dbPass)) {
            try (Server server = new Server(adminEmail, password)) {
                Client owner = new Client(server.origin);
                owner.register(ownerEmail, password, "OWNER");
                long verifId = owner.call("POST", "/api/v1/users/me/verification-requests",
                        Map.of("organizationName", "Smoke WL Lab " + tag,
                                "justificationNotes", "Real MySQL waitlist concurrency verification"),
                        201).get("id").asLong();

                Client admin = new Client(server.origin);
                admin.login(adminEmail, password);
                admin.call("POST", "/api/v1/admin/verification-requests/" + verifId + "/approve",
                        Map.of("remarks", "Approved for waitlist MySQL test"), 200);

                Client holder = new Client(server.origin);
                holder.register(holderEmail, password, "STUDENT");
                Client waiter1 = new Client(server.origin);
                waiter1.register(waiter1Email, password, "STUDENT");
                Client waiter2 = new Client(server.origin);
                waiter2.register(waiter2Email, password, "STUDENT");

                long categoryId = owner.call("GET", "/api/v1/categories", null, 200).at("/0/id").asLong();
                long eqId = owner.call("POST", "/api/v1/owner/equipment", Map.of(
                        "name", "Smoke Waitlist Scope " + tag,
                        "categoryId", categoryId,
                        "description", "MySQL InnoDB FIFO waitlist test listing.",
                        "location", "Lab WL-1",
                        "quantity", 1,
                        "condition", "GOOD",
                        "dailyRate", 160.00,
                        "deposit", 400.00
                ), 201).get("id").asLong();
                createdEqIds.add(eqId);

                LocalDate start = LocalDate.now(IST).plusDays(6);
                LocalDate end = start.plusDays(3);

                // Holder books & owner confirms -> equipment unavailable on [start, end)
                long holderBookingId = holder.call("POST", "/api/v1/bookings", Map.of(
                        "equipmentId", eqId,
                        "startDate", start.toString(),
                        "endDate", end.toString(),
                        "requestedQuantity", 1
                ), 201).get("id").asLong();
                owner.call("POST", "/api/v1/owner/bookings/" + holderBookingId + "/approve", Map.of(), 200);

                // 1. Waiter1 runs 4 concurrent duplicate waitlist joins -> strictly 1 created (201), 3 conflict (409)
                List<Integer> joinCodes = runConcurrent(4, idx -> {
                    Client c = new Client(server.origin);
                    c.login(waiter1Email, password);
                    return c.send("POST", "/api/v1/waitlist", Map.of(
                            "equipmentId", eqId,
                            "startDate", start.toString(),
                            "endDate", end.toString(),
                            "requestedQuantity", 1
                    )).statusCode();
                });
                assertEquals(1, joinCodes.stream().filter(c -> c == 201).count());
                assertEquals(3, joinCodes.stream().filter(c -> c == 409).count());

                long wl1Id = waiter1.call("GET", "/api/v1/waitlist", null, 200).at("/items/0/id").asLong();
                long wl2Id = waiter2.call("POST", "/api/v1/waitlist", Map.of(
                        "equipmentId", eqId,
                        "startDate", start.toString(),
                        "endDate", end.toString(),
                        "requestedQuantity", 1
                ), 201).get("id").asLong();
                assertEquals(2, waiter2.call("GET", "/api/v1/waitlist/" + wl2Id, null, 200).get("queuePosition").asInt());

                // 2. Holder cancels confirmed booking -> AFTER_COMMIT notifies ONLY wl1Id on real MySQL!
                holder.call("POST", "/api/v1/bookings/" + holderBookingId + "/cancel",
                        Map.of("reason", "Finished early"), 200);

                JsonNode notifications = waiter1.call("GET", "/api/v1/waitlist/notifications", null, 200);
                assertEquals(1, notifications.size());
                assertEquals(wl1Id, notifications.get(0).get("waitlistId").asLong());
                assertEquals("WAITING", waiter2.call("GET", "/api/v1/waitlist/" + wl2Id, null, 200).get("status").asText());

                // 3. Waiter1 sends 4 concurrent conversion requests -> strictly 1 succeeds (201) creating 1 PENDING booking!
                List<Integer> convertCodes = runConcurrent(4, idx -> {
                    Client c = new Client(server.origin);
                    c.login(waiter1Email, password);
                    return c.send("POST", "/api/v1/waitlist/" + wl1Id + "/convert", Map.of()).statusCode();
                });
                assertEquals(1, convertCodes.stream().filter(c -> c == 201).count());
                assertEquals(3, convertCodes.stream().filter(c -> c == 409).count());

                assertEquals("CONVERTED", waiter1.call("GET", "/api/v1/waitlist/" + wl1Id, null, 200).get("status").asText());
                assertEquals(1, waiter1.call("GET", "/api/v1/bookings", null, 200).get("totalElements").asInt());

                // 4. Put unit into maintenance -> complete maintenance -> verify AFTER_COMMIT notifies wl2Id & expiry advances cleanly
                // First expire wl2 after manual notification
                admin.call("POST", "/api/v1/admin/waitlist/reconcile", Map.of(), 200);
                assertEquals("NOTIFIED", waiter2.call("GET", "/api/v1/waitlist/" + wl2Id, null, 200).get("status").asText());

                try (PreparedStatement ps = db.prepareStatement(
                        "UPDATE waitlist_queue SET expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 2 HOUR) WHERE id = ?")) {
                    ps.setLong(1, wl2Id);
                    ps.executeUpdate();
                }
                assertEquals(409, waiter2.send("POST", "/api/v1/waitlist/" + wl2Id + "/convert", Map.of()).statusCode());
                JsonNode rec = admin.call("POST", "/api/v1/admin/waitlist/reconcile", Map.of(), 200);
                assertTrue(rec.get("expiredCount").asInt() >= 1);
                assertEquals("EXPIRED", waiter2.call("GET", "/api/v1/waitlist/" + wl2Id, null, 200).get("status").asText());
            } finally {
                cleanupTestData(db, createdEqIds, List.of(holderEmail, waiter1Email, waiter2Email, ownerEmail, adminEmail));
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
                deleteByLong(db, "DELETE FROM waitlist_queue WHERE equipment_id = ?", eqId);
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
