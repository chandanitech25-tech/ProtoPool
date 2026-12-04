package com.protopool.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.mysql.MysqlPersistenceIT.Client;
import com.protopool.mysql.MysqlPersistenceIT.Server;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * Isolated real-MySQL InnoDB concurrency and row-locking integration verification.
 * Cleans up only its own smoke-conc-* accounts and equipment records after verification.
 */
class MysqlConcurrencyIT {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void mysqlInnoDbRowLockingPreventsLostUpdatesDuplicatesAndDeadlocks() throws Exception {
        String url = System.getenv("DB_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://(localhost|127\\.0\\.0\\.1)(:[0-9]+)?/protopool(\\?.*)?"),
                "Set DB_URL to the dedicated local protopool database");
        assertEquals("protopool_app", System.getenv("DB_USERNAME"));
        String dbPass = System.getenv("DB_PASSWORD");
        assertFalse(dbPass == null || dbPass.isBlank(), "Set DB_PASSWORD privately");
        assertTrue(System.getenv().getOrDefault("JWT_SECRET", "").getBytes(StandardCharsets.UTF_8).length >= 32,
                "Set a stable JWT_SECRET of at least 32 bytes");

        String tag = UUID.randomUUID().toString().substring(0, 8);
        String adminEmail = "smoke-conc-admin-" + tag + "@example.test";
        String ownerEmail = "smoke-conc-owner-" + tag + "@example.test";
        String password = UUID.randomUUID().toString();
        List<Long> createdEqIds = new ArrayList<>();

        try (Connection db = DriverManager.getConnection(url, "protopool_app", dbPass)) {
            try (Server server = new Server(adminEmail, password)) {
                Client owner = new Client(server.origin);
                owner.register(ownerEmail, password, "OWNER");
                long verifId = owner.call("POST", "/api/v1/users/me/verification-requests",
                        Map.of("organizationName", "Smoke Concurrency Lab " + tag,
                                "justificationNotes", "Real MySQL concurrency verification"),
                        201).get("id").asLong();

                Client admin = new Client(server.origin);
                admin.login(adminEmail, password);
                admin.call("POST", "/api/v1/admin/verification-requests/" + verifId + "/approve",
                        Map.of("remarks", "Approved for MySQL concurrency IT"), 200);

                long categoryId = owner.call("GET", "/api/v1/categories", null, 200).at("/0/id").asLong();
                long bulkEqId = createListing(owner, categoryId, "Smoke Conc Bulk " + tag, 2);
                createdEqIds.add(bulkEqId);

                // Scenario A: 6 parallel stock increments under InnoDB FOR UPDATE
                List<Integer> addStatuses = runConcurrentClients(6, idx -> {
                    Client c = new Client(server.origin);
                    c.login(ownerEmail, password);
                    return c.send("POST", "/api/v1/owner/inventory/" + bulkEqId + "/stock",
                            Map.of("quantity", 1, "reason", "MySQL concurrent add #" + idx)).statusCode();
                });
                assertEquals(6, addStatuses.stream().filter(s -> s == 200).count(), "All 6 additions must succeed");
                JsonNode detailAfterAdds = owner.call("GET", "/api/v1/owner/inventory/" + bulkEqId, null, 200);
                assertEquals(8, detailAfterAdds.at("/stock/availableQuantity").asInt());

                // Scenario B: Competing last-unit transition contention under InnoDB FOR UPDATE
                long singleEqId = createListing(owner, categoryId, "Smoke Conc LastUnit " + tag, 1);
                createdEqIds.add(singleEqId);
                List<Integer> lastUnitStatuses = runConcurrentClients(4, idx -> {
                    Client c = new Client(server.origin);
                    c.login(ownerEmail, password);
                    String target = (idx % 2 == 0) ? "DAMAGED" : "MAINTENANCE";
                    return c.send("POST", "/api/v1/owner/inventory/" + singleEqId + "/adjust",
                            Map.of("fromStatus", "AVAILABLE", "toStatus", target,
                                    "quantity", 1, "reason", "MySQL last-unit race #" + idx)).statusCode();
                });
                assertEquals(1, lastUnitStatuses.stream().filter(s -> s == 200).count());
                assertEquals(3, lastUnitStatuses.stream().filter(s -> s == 400).count());
                assertEquals(0, lastUnitStatuses.stream().filter(s -> s >= 500).count());
                assertEquals(0, owner.call("GET", "/api/v1/owner/inventory/" + singleEqId, null, 200)
                        .at("/stock/availableQuantity").asInt());

                // Scenario C: Duplicate asset code registration under InnoDB unique index + lock
                String sharedCode = ("MYSQL-" + tag).toUpperCase();
                List<Integer> assetStatuses = runConcurrentClients(4, idx -> {
                    Client c = new Client(server.origin);
                    c.login(ownerEmail, password);
                    return c.send("POST", "/api/v1/owner/inventory/" + bulkEqId + "/assets",
                            Map.of("assetCode", sharedCode, "serialNumber", "MY-" + idx,
                                    "condition", "GOOD", "allocateFromExistingStock", false)).statusCode();
                });
                assertEquals(1, assetStatuses.stream().filter(s -> s == 201).count());
                assertEquals(3, assetStatuses.stream().filter(s -> s == 409).count());
                assertEquals(0, assetStatuses.stream().filter(s -> s >= 500).count());
                assertEquals(9, owner.call("GET", "/api/v1/owner/inventory/" + bulkEqId, null, 200)
                        .at("/stock/availableQuantity").asInt());

                // Scenario D: Concurrent listing edit vs stock mutation (parent -> child lock order verification)
                long initialListingVersion = owner.call("GET", "/api/v1/equipment/" + bulkEqId, null, 200)
                        .at("/version").asLong(0L);
                List<Integer> mixedStatuses = runConcurrentClients(4, idx -> {
                    Client c = new Client(server.origin);
                    c.login(ownerEmail, password);
                    if (idx % 2 == 0) {
                        Map<String, Object> editBody = new LinkedHashMap<>();
                        editBody.put("name", "Smoke Conc Bulk " + tag);
                        editBody.put("categoryId", categoryId);
                        editBody.put("description", "InnoDB parent->child lock ordering verification.");
                        editBody.put("location", "Lab M-" + idx);
                        editBody.put("quantity", 9);
                        editBody.put("condition", "GOOD");
                        editBody.put("dailyRate", 125.00);
                        editBody.put("version", initialListingVersion);
                        return c.send("PUT", "/api/v1/owner/equipment/" + bulkEqId, editBody).statusCode();
                    }
                    return c.send("POST", "/api/v1/owner/inventory/" + bulkEqId + "/stock",
                            Map.of("quantity", 1, "reason", "Concurrent mixed add #" + idx)).statusCode();
                });
                assertTrue(mixedStatuses.stream().allMatch(s -> s == 200 || s == 409),
                        "Unexpected status codes under mixed lock contention: " + mixedStatuses);
                int invAvail = owner.call("GET", "/api/v1/owner/inventory/" + bulkEqId, null, 200)
                        .at("/stock/availableQuantity").asInt();
                int listingQty = owner.call("GET", "/api/v1/equipment/" + bulkEqId, null, 200)
                        .at("/quantity").asInt();
                assertEquals(invAvail, listingQty, "Listing quantity and authoritative inventory must match");

                // Scenario E: Real MySQL Maintenance Lifecycle, Bypass Prevention & Concurrent Completion
                long maintEqId = createListing(owner, categoryId, "Smoke Conc Maint " + tag, 2);
                createdEqIds.add(maintEqId);
                long maintId = owner.call("POST", "/api/v1/owner/maintenance", Map.of(
                        "equipmentId", maintEqId,
                        "quantity", 1,
                        "sourceStatus", "AVAILABLE",
                        "issueDescription", "MySQL InnoDB maintenance lock & cost persistence check",
                        "estimatedCost", 250.00
                ), 201).get("id").asLong();
                assertEquals(1, owner.call("GET", "/api/v1/owner/inventory/" + maintEqId, null, 200)
                        .at("/stock/maintenanceQuantity").asInt());

                // Bypassing active maintenance via generic adjust must fail cleanly with 400
                assertEquals(400, owner.send("POST", "/api/v1/owner/inventory/" + maintEqId + "/adjust", Map.of(
                        "fromStatus", "MAINTENANCE", "toStatus", "AVAILABLE",
                        "quantity", 1, "reason", "MySQL bypass attempt")).statusCode());

                owner.call("POST", "/api/v1/owner/maintenance/" + maintId + "/start",
                        Map.of("notes", "Started on MySQL", "estimatedCost", 300.00), 200);

                // Concurrent completion race against MySQL InnoDB -> exactly 1 succeeds, 3 fail cleanly
                List<Integer> completeStatuses = runConcurrentClients(4, idx -> {
                    Client c = new Client(server.origin);
                    c.login(ownerEmail, password);
                    return c.send("POST", "/api/v1/owner/maintenance/" + maintId + "/complete", Map.of(
                            "maintenanceCost", 425.50,
                            "resolutionNotes", "MySQL concurrent repair #" + idx)).statusCode();
                });
                assertEquals(1, completeStatuses.stream().filter(s -> s == 200).count());
                assertEquals(3, completeStatuses.stream().filter(s -> s == 400 || s == 409).count());
                assertEquals(0, completeStatuses.stream().filter(s -> s >= 500).count());

                assertEquals(2, owner.call("GET", "/api/v1/owner/inventory/" + maintEqId, null, 200)
                        .at("/stock/availableQuantity").asInt());
                assertEquals(0, owner.call("GET", "/api/v1/owner/inventory/" + maintEqId, null, 200)
                        .at("/stock/maintenanceQuantity").asInt());
                JsonNode maintSummary = owner.call("GET", "/api/v1/owner/maintenance/summary", null, 200);
                assertEquals("INR", maintSummary.get("currency").asText());
                assertEquals(425.50, maintSummary.get("totalMaintenanceCost").asDouble(), 0.001);
            } finally {
                cleanupTestData(db, createdEqIds, List.of(adminEmail, ownerEmail));
            }
        }
    }

    private static long createListing(Client owner, long categoryId, String name, int quantity) throws Exception {
        return owner.call("POST", "/api/v1/owner/equipment", Map.of(
                "name", name,
                "categoryId", categoryId,
                "description", "Isolated MySQL concurrency integration listing.",
                "location", "Lab M-101",
                "quantity", quantity,
                "condition", "GOOD",
                "dailyRate", 120.00
        ), 201).get("id").asLong();
    }

    private static List<Integer> runConcurrentClients(int threads, IntStatusTask task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Future<Integer>> futures = new ArrayList<>(threads);
        try {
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
            assertTrue(ready.await(10, TimeUnit.SECONDS), "Workers did not prepare cleanly");
            start.countDown();
            assertTrue(done.await(30, TimeUnit.SECONDS), "MySQL concurrency workers timed out or deadlocked");

            List<Integer> statuses = new ArrayList<>(threads);
            for (Future<Integer> future : futures) {
                statuses.add(future.get(10, TimeUnit.SECONDS));
            }
            return statuses;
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
