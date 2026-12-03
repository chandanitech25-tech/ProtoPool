package com.protopool.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.common.exception.GlobalExceptionHandler;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.InventoryDtos.AddStockRequest;
import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.TrackingMode;
import com.protopool.inventory.repository.EquipmentAssetRepository;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.repository.InventoryMovementRepository;
import com.protopool.inventory.service.InventoryService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:protopool_conc;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=10000",
                "spring.datasource.hikari.maximum-pool-size=16"
        }
)
@ActiveProfiles("test")
class InventoryConcurrencyIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private InventoryService inventoryService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private EquipmentAssetRepository assetRepository;
    @Autowired private InventoryMovementRepository movementRepository;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper json;
    @Autowired private TransactionTemplate txTemplate;
    @Autowired private EntityManager em;
    @Autowired private GlobalExceptionHandler exceptionHandler;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final List<Long> trackedEquipmentIds = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> trackedUserIds = Collections.synchronizedList(new ArrayList<>());

    @AfterEach
    void cleanUpTestRecords() {
        List<Long> eqIds = new ArrayList<>(trackedEquipmentIds);
        List<Long> userIds = new ArrayList<>(trackedUserIds);
        trackedEquipmentIds.clear();
        trackedUserIds.clear();

        if (eqIds.isEmpty() && userIds.isEmpty()) {
            return;
        }
        txTemplate.executeWithoutResult(status -> {
            if (!eqIds.isEmpty()) {
                em.createQuery("DELETE FROM InventoryMovement m WHERE m.equipment.id IN :ids")
                        .setParameter("ids", eqIds).executeUpdate();
                em.createQuery("DELETE FROM EquipmentAsset a WHERE a.equipment.id IN :ids")
                        .setParameter("ids", eqIds).executeUpdate();
                em.createQuery("DELETE FROM EquipmentInventory ei WHERE ei.equipmentId IN :ids")
                        .setParameter("ids", eqIds).executeUpdate();
                em.createQuery("DELETE FROM EquipmentListing e WHERE e.id IN :ids")
                        .setParameter("ids", eqIds).executeUpdate();
            }
            if (!userIds.isEmpty()) {
                em.createQuery("DELETE FROM User u WHERE u.id IN :ids")
                        .setParameter("ids", userIds).executeUpdate();
            }
        });
    }

    @Test
    void concurrentStockAdditionsPreserveTotalWithoutLostUpdates() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Concurrent Stepper Motor", 2);
        String token = bearer(owner);

        int threads = 8;
        List<HttpResult> results = runConcurrently(threads, idx -> postJson(
                "/api/v1/owner/inventory/" + eqId + "/stock",
                token,
                Map.of("quantity", 1, "reason", "Batch restock #" + idx)
        ));

        assertThat(results).hasSize(threads);
        assertThat(results).allSatisfy(r -> assertThat(r.status()).isEqualTo(200));

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        EquipmentListing listing = findListing(eqId);
        assertThat(inv.getAvailableQuantity()).isEqualTo(10);
        assertThat(listing.getQuantity()).isEqualTo(10);
        assertThat(movementRepository.countByEquipmentId(eqId)).isEqualTo(9);
    }

    @Test
    void concurrentLastUnitDeductionsAllowOnlyOneWinnerAndPreventNegativeStock() throws Exception {
        User owner = createUser(Role.CLUB_ADMIN, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Last Thermal Camera", 1);
        String token = bearer(owner);

        int threads = 6;
        List<HttpResult> results = runConcurrently(threads, idx -> {
            String targetStatus = (idx % 2 == 0) ? "DAMAGED" : "MAINTENANCE";
            return postJson(
                    "/api/v1/owner/inventory/" + eqId + "/adjust",
                    token,
                    Map.of(
                            "fromStatus", "AVAILABLE",
                            "toStatus", targetStatus,
                            "quantity", 1,
                            "reason", "Competing transition #" + idx
                    )
            );
        });

        long okCount = results.stream().filter(r -> r.status() == 200).count();
        long rejectedCount = results.stream().filter(r -> r.status() == 400).count();
        assertThat(okCount).isEqualTo(1);
        assertThat(rejectedCount).isEqualTo(threads - 1);
        assertThat(results).noneMatch(r -> r.status() >= 500);

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        EquipmentListing listing = findListing(eqId);
        assertThat(inv.getAvailableQuantity()).isZero();
        assertThat(inv.getDamagedQuantity() + inv.getMaintenanceQuantity()).isEqualTo(1);
        assertThat(listing.getStatus()).isEqualTo(EquipmentListing.Status.INACTIVE);
        assertThat(movementRepository.countByEquipmentId(eqId)).isEqualTo(2);
    }

    @Test
    void concurrentOptimisticVersionConflictRejectsStaleWritersWith409() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Optimistic Lock IMU", 4);
        String token = bearer(owner);

        long initialVersion = inventoryRepository.findById(eqId).orElseThrow().getVersion();
        int threads = 4;

        List<HttpResult> results = runConcurrently(threads, idx -> postJson(
                "/api/v1/owner/inventory/" + eqId + "/stock",
                token,
                Map.of("quantity", 2, "reason", "Expected-version update #" + idx, "version", initialVersion)
        ));

        long winners = results.stream().filter(r -> r.status() == 200).count();
        long conflicts = results.stream().filter(r -> r.status() == 409).count();
        assertThat(winners).isEqualTo(1);
        assertThat(conflicts).isEqualTo(threads - 1);

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isEqualTo(6);
        assertThat(inv.getVersion()).isEqualTo(initialVersion + 1);
    }

    @Test
    void concurrentDuplicateAssetCodeRegistrationAllowsOnlyOne() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Scope Probe Set", 1);
        String token = bearer(owner);
        String duplicateCode = "CONC-UNIQ-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        int threads = 6;
        List<HttpResult> results = runConcurrently(threads, idx -> postJson(
                "/api/v1/owner/inventory/" + eqId + "/assets",
                token,
                Map.of(
                        "assetCode", duplicateCode,
                        "serialNumber", "SN-" + idx,
                        "condition", "GOOD",
                        "allocateFromExistingStock", false,
                        "notes", "Race asset registration"
                )
        ));

        long created = results.stream().filter(r -> r.status() == 201).count();
        long conflicts = results.stream().filter(r -> r.status() == 409).count();
        assertThat(created).isEqualTo(1);
        assertThat(conflicts).isEqualTo(threads - 1);
        assertThat(results).noneMatch(r -> r.status() >= 500);

        List<EquipmentAsset> assets = assetRepository.searchByEquipment(eqId, null, null);
        assertThat(assets).hasSize(1);
        assertThat(assets.get(0).getAssetCode()).isEqualTo(duplicateCode);

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isEqualTo(2);
    }

    @Test
    void concurrentAutoGeneratedAssetRegistrationCreatesDistinctCodesAndKeepsStockExact() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Auto-Code Jetson Kit", 1);
        String token = bearer(owner);

        int threads = 6;
        List<HttpResult> results = runConcurrently(threads, idx -> postJson(
                "/api/v1/owner/inventory/" + eqId + "/assets",
                token,
                Map.of(
                        "serialNumber", "JET-" + UUID.randomUUID().toString().substring(0, 8),
                        "condition", "NEW",
                        "allocateFromExistingStock", false
                )
        ));

        assertThat(results).hasSize(threads);
        assertThat(results).allSatisfy(r -> assertThat(r.status()).isEqualTo(201));

        Set<String> codes = new HashSet<>();
        for (HttpResult res : results) {
            String code = json.readTree(res.body()).at("/data/assetCode").asText();
            assertThat(code).startsWith("PP-" + eqId + "-");
            codes.add(code);
        }
        assertThat(codes).hasSize(threads);

        // Registering serialized units alongside 1 initial unserialized unit marks HYBRID
        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isEqualTo(7);
        assertThat(inv.getTrackingMode()).isEqualTo(TrackingMode.HYBRID);
        assertThat(assetRepository.searchByEquipment(eqId, null, null)).hasSize(threads);
    }

    @Test
    void concurrentListingEditAndStockMutationNeverDeadlockAndKeepQuantitySynchronized() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long catId = firstCategoryId();
        long eqId = createEquipment(owner, "Concurrent Arm Controller", 5);
        long initialListingVersion = findListing(eqId).getVersion();
        String token = bearer(owner);

        int threads = 6;
        List<HttpResult> results = runConcurrently(threads, idx -> {
            if (idx % 2 == 0) {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("name", "Concurrent Arm Controller");
                body.put("categoryId", catId);
                body.put("description", "Concurrent edit test keeping listing and inventory locked consistently.");
                body.put("location", "Lab " + (100 + idx));
                body.put("quantity", 5);
                body.put("condition", "GOOD");
                body.put("dailyRate", "250.00");
                body.put("version", initialListingVersion);
                return sendJson("PUT", "/api/v1/owner/equipment/" + eqId, token, body);
            }
            return postJson(
                    "/api/v1/owner/inventory/" + eqId + "/stock",
                    token,
                    Map.of("quantity", 1, "reason", "Concurrent stock add #" + idx)
            );
        });

        assertThat(results).hasSize(threads);
        assertThat(results).noneMatch(r -> r.status() >= 500);
        assertThat(results).allSatisfy(r -> assertThat(r.status()).isIn(200, 409));

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        EquipmentListing listing = findListing(eqId);
        assertThat(listing.getQuantity()).isEqualTo(inv.getAvailableQuantity());
        assertThat(inv.getAvailableQuantity()).isGreaterThanOrEqualTo(5);
    }

    @Test
    void concurrentSerializedAssetTransitionsPreventDoubleTransitionAndAggregateCleanly() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Robotic Gripper Array", 1);
        String token = bearer(owner);

        // Allocate 1 serialized unit from existing bulk stock (available=1, serialized=1)
        HttpResult regSingle = postJson("/api/v1/owner/inventory/" + eqId + "/assets", token,
                Map.of("assetCode", "GRIP-RACE-1", "condition", "GOOD", "allocateFromExistingStock", true));
        assertThat(regSingle.status()).isEqualTo(201);
        long singleAssetId = json.readTree(regSingle.body()).at("/data/id").asLong();

        // Part A: 5 threads race to transition the exact same serialized assetId
        List<HttpResult> sameAssetRace = runConcurrently(5, idx -> postJson(
                "/api/v1/owner/inventory/" + eqId + "/adjust",
                token,
                Map.of(
                        "fromStatus", "AVAILABLE",
                        "toStatus", (idx % 2 == 0) ? "MAINTENANCE" : "DAMAGED",
                        "assetId", singleAssetId,
                        "reason", "Same-asset race #" + idx
                )
        ));
        assertThat(sameAssetRace.stream().filter(r -> r.status() == 200).count()).isEqualTo(1);
        assertThat(sameAssetRace.stream().filter(r -> r.status() == 400).count()).isEqualTo(4);
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isZero();

        // Part B: Add 4 distinct serialized units, then transition all 4 concurrently to MAINTENANCE
        List<Long> assetIds = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            HttpResult reg = postJson("/api/v1/owner/inventory/" + eqId + "/assets", token,
                    Map.of("assetCode", "GRIP-PAR-" + i, "condition", "NEW", "allocateFromExistingStock", false));
            assertThat(reg.status()).isEqualTo(201);
            assetIds.add(json.readTree(reg.body()).at("/data/id").asLong());
        }
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isEqualTo(4);

        List<HttpResult> parallelDistinct = runConcurrently(4, idx -> postJson(
                "/api/v1/owner/inventory/" + eqId + "/adjust",
                token,
                Map.of(
                        "fromStatus", "AVAILABLE",
                        "toStatus", "MAINTENANCE",
                        "assetId", assetIds.get(idx),
                        "reason", "Parallel distinct calibration #" + idx
                )
        ));
        assertThat(parallelDistinct).allSatisfy(r -> assertThat(r.status()).isEqualTo(200));

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isZero();
        assertThat(inv.getMaintenanceQuantity() + inv.getDamagedQuantity()).isEqualTo(5);
    }

    @Test
    void concurrentCrossOwnerAndStudentMutationsAreRejectedCleanly() throws Exception {
        User ownerA = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User ownerB = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        long eqId = createEquipment(ownerA, "Protected Drone Frame", 3);

        String tokenA = bearer(ownerA);
        String tokenB = bearer(ownerB);
        String tokenStudent = bearer(student);

        List<HttpResult> results = runConcurrently(6, idx -> {
            if (idx == 0) {
                return postJson("/api/v1/owner/inventory/" + eqId + "/stock", tokenA,
                        Map.of("quantity", 2, "reason", "Authorized owner restock"));
            }
            if (idx % 2 == 1) {
                return postJson("/api/v1/owner/inventory/" + eqId + "/stock", tokenB,
                        Map.of("quantity", 5, "reason", "Unauthorized cross-owner add"));
            }
            return postJson("/api/v1/owner/inventory/" + eqId + "/adjust", tokenStudent,
                    Map.of("fromStatus", "AVAILABLE", "toStatus", "DAMAGED", "quantity", 1, "reason", "Student tamper"));
        });

        assertThat(results.get(0).status()).isEqualTo(200);
        for (int i = 1; i < results.size(); i++) {
            int expected = (i % 2 == 1) ? 404 : 403;
            assertThat(results.get(i).status()).isEqualTo(expected);
        }

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isEqualTo(5);
        assertThat(movementRepository.countByEquipmentId(eqId)).isEqualTo(2);
    }

    @Test
    void midTransactionFailureRollsBackStockAssetsAndMovementsAtomically() {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Rollback Check Sensor", 2);
        String beforeAvailableReason = "Committed baseline";
        inventoryService.addStock(eqId, owner.getEmail(), new AddStockRequest(1, beforeAvailableReason, null));

        long assetsBefore = assetRepository.searchByEquipment(eqId, null, null).size();
        long movementsBefore = movementRepository.countByEquipmentId(eqId);
        int availableBefore = inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity();

        try {
            txTemplate.executeWithoutResult(status -> {
                inventoryService.addStock(eqId, owner.getEmail(), new AddStockRequest(4, "Should roll back", null));
                EquipmentListing listing = em.find(EquipmentListing.class, eqId);
                EquipmentAsset tempAsset = new EquipmentAsset();
                tempAsset.setEquipment(listing);
                tempAsset.setAssetCode("ROLLBACK-TMP-" + eqId);
                tempAsset.setCondition(Condition.GOOD);
                tempAsset.setStatus(InventoryStatus.AVAILABLE);
                assetRepository.saveAndFlush(tempAsset);
                throw new RuntimeException("Simulated mid-transaction failure after flush");
            });
        } catch (RuntimeException expected) {
            assertThat(expected.getMessage()).contains("Simulated mid-transaction failure");
        }

        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isEqualTo(availableBefore);
        assertThat(findListing(eqId).getQuantity()).isEqualTo(availableBefore);
        assertThat(assetRepository.searchByEquipment(eqId, null, null)).hasSize((int) assetsBefore);
        assertThat(movementRepository.countByEquipmentId(eqId)).isEqualTo(movementsBefore);
    }

    @Test
    void concurrencyExceptionsMapToClean409WithoutStackTraces() {
        var optResp = exceptionHandler.handleOptimisticLockConflict(
                new ObjectOptimisticLockingFailureException("EquipmentInventory", 1L));
        assertThat(optResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(optResp.getBody()).isNotNull();
        assertThat(optResp.getBody().success()).isFalse();
        assertThat(optResp.getBody().message()).doesNotContain("Hibernate", "Exception", "SQL");

        var lockResp = exceptionHandler.handleLockContention(
                new CannotAcquireLockException("Deadlock found when trying to get lock"));
        assertThat(lockResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(lockResp.getBody()).isNotNull();
        assertThat(lockResp.getBody().message()).doesNotContain("Deadlock found");

        var integrityResp = exceptionHandler.handleDataIntegrityConflict(
                new DataIntegrityViolationException("Duplicate entry 'PP-1' for key 'uq_asset_code'"));
        assertThat(integrityResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(integrityResp.getBody()).isNotNull();
        assertThat(integrityResp.getBody().message()).doesNotContain("uq_asset_code", "SQL");
    }

    private List<HttpResult> runConcurrently(int threads, IntTask task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger failures = new AtomicInteger(0);

        List<Future<HttpResult>> futures = new ArrayList<>(threads);
        try {
            for (int i = 0; i < threads; i++) {
                final int index = i;
                Callable<HttpResult> worker = () -> {
                    ready.countDown();
                    assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                    try {
                        return task.run(index);
                    } catch (Throwable ex) {
                        failures.incrementAndGet();
                        throw ex;
                    } finally {
                        done.countDown();
                    }
                };
                futures.add(pool.submit(worker));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS))
                    .as("All worker threads should reach the barrier promptly")
                    .isTrue();
            start.countDown();
            assertThat(done.await(20, TimeUnit.SECONDS))
                    .as("All concurrent requests must finish without deadlocks")
                    .isTrue();
            assertThat(failures.get()).isZero();

            List<HttpResult> results = new ArrayList<>(threads);
            for (Future<HttpResult> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private HttpResult postJson(String path, String bearerToken, Map<String, Object> payload) throws Exception {
        return sendJson("POST", path, bearerToken, payload);
    }

    private HttpResult sendJson(String method, String path, String bearerToken, Map<String, Object> payload)
            throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", bearerToken)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        return new HttpResult(resp.statusCode(), resp.body());
    }

    private User createUser(Role role, VerificationStatus verif) {
        User user = new User();
        user.setFullName(role.name() + " Concurrency Custodian");
        user.setEmail("conc-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed-password");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(AccountStatus.ACTIVE);
        user.setInstitutionName("ProtoPool Concurrency Lab");
        User saved = userRepository.saveAndFlush(user);
        trackedUserIds.add(saved.getId());
        return saved;
    }

    private long createEquipment(User owner, String name, int quantity) {
        long id = equipmentService.create(owner.getEmail(), new Input(
                name, firstCategoryId(), "BrandZ", "Model-C",
                "Equipment listing created for concurrency integration verification.",
                "Lab C-101", quantity, Condition.GOOD,
                new BigDecimal("199.00"), null, null, Map.of("Voltage", "12V"), null
        )).id();
        trackedEquipmentIds.add(id);
        return id;
    }

    private EquipmentListing findListing(long equipmentId) {
        return em.find(EquipmentListing.class, equipmentId);
    }

    private long firstCategoryId() {
        return em.createQuery("SELECT c FROM EquipmentCategory c ORDER BY c.id", EquipmentCategory.class)
                .setMaxResults(1)
                .getSingleResult()
                .getId();
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }

    @FunctionalInterface
    private interface IntTask {
        HttpResult run(int index) throws Exception;
    }

    private record HttpResult(int status, String body) {
    }
}
