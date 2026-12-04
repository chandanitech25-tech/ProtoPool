package com.protopool.inventory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.InventoryDtos.RegisterAssetRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CompleteMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CreateMaintenanceRequest;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.MaintenanceStatus;
import com.protopool.inventory.model.MovementType;
import com.protopool.inventory.repository.EquipmentAssetRepository;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.repository.InventoryMovementRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.inventory.service.InventoryService;
import com.protopool.inventory.service.MaintenanceService;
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
import org.springframework.data.domain.PageRequest;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:protopool_maint_conc;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=10000",
                "spring.datasource.hikari.maximum-pool-size=16"
        }
)
@ActiveProfiles("test")
class MaintenanceConcurrencyIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private InventoryService inventoryService;
    @Autowired private MaintenanceService maintenanceService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private EquipmentAssetRepository assetRepository;
    @Autowired private InventoryMovementRepository movementRepository;
    @Autowired private MaintenanceRecordRepository maintenanceRepository;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper json;
    @Autowired private TransactionTemplate txTemplate;
    @Autowired private EntityManager em;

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
                em.createQuery("DELETE FROM MaintenanceRecord m WHERE m.equipment.id IN :ids")
                        .setParameter("ids", eqIds).executeUpdate();
                em.createQuery("DELETE FROM InventoryMovement im WHERE im.equipment.id IN :ids")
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
    void concurrentMaintenanceRequestsForSameSerializedAssetAllowOnlyOneWinner() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Concurrent Robotic Arm", 1);
        long assetId = inventoryService.registerAsset(eqId, owner.getEmail(),
                new RegisterAssetRequest("ARM-CONC-1", "SN-AC1", Condition.GOOD, null, true,
                        InventoryStatus.AVAILABLE, "Track arm")).id();
        String token = bearer(owner);

        int threads = 5;
        List<HttpResult> results = runConcurrently(threads, idx -> sendJson(
                "POST",
                "/api/v1/owner/maintenance",
                token,
                Map.of(
                        "equipmentId", eqId,
                        "assetId", assetId,
                        "sourceStatus", "AVAILABLE",
                        "issueDescription", "Concurrent actuator fault report #" + idx
                )
        ));

        long created = results.stream().filter(r -> r.status() == 201).count();
        long rejected = results.stream().filter(r -> r.status() == 400 || r.status() == 409).count();
        assertThat(created).isEqualTo(1);
        assertThat(rejected).isEqualTo(threads - 1);
        assertThat(results).noneMatch(r -> r.status() >= 500);

        var inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isZero();
        assertThat(inv.getMaintenanceQuantity()).isEqualTo(1);
        assertThat(assetRepository.findById(assetId).orElseThrow().getStatus()).isEqualTo(InventoryStatus.MAINTENANCE);
        assertThat(maintenanceRepository.findByEquipmentIdOrderByReportedAtDescIdDesc(eqId)).hasSize(1);
    }

    @Test
    void concurrentBulkMaintenanceRequestsNeverExceedAvailableStock() throws Exception {
        User owner = createUser(Role.CLUB_ADMIN, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "IMU Sensor Batch", 3);
        String token = bearer(owner);

        int threads = 6;
        List<HttpResult> results = runConcurrently(threads, idx -> sendJson(
                "POST",
                "/api/v1/owner/maintenance",
                token,
                Map.of(
                        "equipmentId", eqId,
                        "quantity", 1,
                        "sourceStatus", "AVAILABLE",
                        "issueDescription", "Drift recalibration unit #" + idx
                )
        ));

        assertThat(results.stream().filter(r -> r.status() == 201).count()).isEqualTo(3);
        assertThat(results.stream().filter(r -> r.status() == 400).count()).isEqualTo(3);
        assertThat(results).noneMatch(r -> r.status() >= 500);

        var inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isZero();
        assertThat(inv.getMaintenanceQuantity()).isEqualTo(3);
        assertThat(maintenanceRepository.findByEquipmentIdOrderByReportedAtDescIdDesc(eqId)).hasSize(3);
    }

    @Test
    void concurrentMaintenanceCompletionAttemptsCompleteOnceWithoutDoubleStockIncrement() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Concurrent Stepper Pack", 2);
        long maintId = maintenanceService.createMaintenanceRequest(
                owner.getEmail(),
                new CreateMaintenanceRequest(eqId, null, 2, InventoryStatus.AVAILABLE,
                        "Coil overheating check", Condition.FAIR, null, new BigDecimal("200.00"))
        ).id();
        String token = bearer(owner);

        int threads = 5;
        List<HttpResult> results = runConcurrently(threads, idx -> sendJson(
                "POST",
                "/api/v1/owner/maintenance/" + maintId + "/complete",
                token,
                Map.of("maintenanceCost", 350.00, "resolutionNotes", "Replaced driver #" + idx)
        ));

        assertThat(results.stream().filter(r -> r.status() == 200).count()).isEqualTo(1);
        assertThat(results.stream().filter(r -> r.status() == 400 || r.status() == 409).count()).isEqualTo(4);
        assertThat(results).noneMatch(r -> r.status() >= 500);

        var inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isEqualTo(2);
        assertThat(inv.getMaintenanceQuantity()).isZero();
        assertThat(maintenanceRepository.findById(maintId).orElseThrow().getStatus())
                .isEqualTo(MaintenanceStatus.COMPLETED);

        long completeMovements = movementRepository
                .findByEquipmentIdOrderByCreatedAtDescIdDesc(eqId, PageRequest.of(0, 50))
                .getContent().stream()
                .filter(m -> m.getMovementType() == MovementType.MAINTENANCE_COMPLETE)
                .count();
        assertThat(completeMovements).isEqualTo(1);
    }

    @Test
    void concurrentCancellationAndCompletionYieldOneDeterministicOutcomeWithoutDeadlocks() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Competing Outcome Lidar", 2);
        long maintId = maintenanceService.createMaintenanceRequest(
                owner.getEmail(),
                new CreateMaintenanceRequest(eqId, null, 2, InventoryStatus.AVAILABLE,
                        "Mirror alignment", Condition.GOOD, null, null)
        ).id();
        String token = bearer(owner);

        int threads = 4;
        List<HttpResult> results = runConcurrently(threads, idx -> {
            if (idx % 2 == 0) {
                return sendJson("POST", "/api/v1/owner/maintenance/" + maintId + "/cancel", token,
                        Map.of("reason", "Cancel race #" + idx));
            }
            return sendJson("POST", "/api/v1/owner/maintenance/" + maintId + "/complete", token,
                    Map.of("maintenanceCost", 120.00, "resolutionNotes", "Complete race #" + idx));
        });

        assertThat(results.stream().filter(r -> r.status() == 200).count()).isEqualTo(1);
        assertThat(results.stream().filter(r -> r.status() == 400 || r.status() == 409).count()).isEqualTo(3);
        assertThat(results).noneMatch(r -> r.status() >= 500);

        var inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isEqualTo(2);
        assertThat(inv.getMaintenanceQuantity()).isZero();
        assertThat(maintenanceRepository.findById(maintId).orElseThrow().getStatus())
                .isIn(MaintenanceStatus.CANCELLED, MaintenanceStatus.COMPLETED);
    }

    @Test
    void concurrentMaintenanceAndOrdinaryInventoryAdjustmentsNeverDeadlockOrBypass() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "LockContention ESC", 3);
        long activeMaintId = maintenanceService.createMaintenanceRequest(
                owner.getEmail(),
                new CreateMaintenanceRequest(eqId, null, 1, InventoryStatus.AVAILABLE,
                        "Active maintenance lock test", null, null, null)
        ).id();
        String token = bearer(owner);

        // Now available=2, maintenance=1 (tied to activeMaintId)
        int threads = 6;
        List<HttpResult> results = runConcurrently(threads, idx -> switch (idx % 3) {
            case 0 -> sendJson("POST", "/api/v1/owner/maintenance", token,
                    Map.of("equipmentId", eqId, "quantity", 1, "sourceStatus", "AVAILABLE",
                            "issueDescription", "Concurrent request #" + idx));
            case 1 -> sendJson("POST", "/api/v1/owner/inventory/" + eqId + "/adjust", token,
                    Map.of("fromStatus", "MAINTENANCE", "toStatus", "AVAILABLE", "quantity", 1,
                            "reason", "Attempt maintenance bypass #" + idx));
            default -> sendJson("POST", "/api/v1/owner/maintenance/" + activeMaintId + "/complete", token,
                    Map.of("maintenanceCost", 100.00, "resolutionNotes", "Concurrent complete #" + idx));
        });

        assertThat(results).hasSize(threads);
        assertThat(results).noneMatch(r -> r.status() >= 500);

        var inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isGreaterThanOrEqualTo(0);
        assertThat(inv.getMaintenanceQuantity()).isGreaterThanOrEqualTo(0);
        assertThat(inv.getTotalActiveQuantity()).isEqualTo(3);

        // Sum of OPEN/IN_PROGRESS maintenance records must equal remaining maintenanceQuantity
        long openAndInProgressUnits = maintenanceRepository.findByEquipmentIdOrderByReportedAtDescIdDesc(eqId)
                .stream()
                .filter(m -> m.getStatus() == MaintenanceStatus.OPEN || m.getStatus() == MaintenanceStatus.IN_PROGRESS)
                .mapToLong(m -> m.getQuantity())
                .sum();
        assertThat(inv.getMaintenanceQuantity()).isEqualTo((int) openAndInProgressUnits);
    }

    @Test
    void midTransactionFailureDuringMaintenanceCompletionRollsBackStockAssetAndRecord() {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Atomic Rollback Camera", 1);
        long assetId = inventoryService.registerAsset(eqId, owner.getEmail(),
                new RegisterAssetRequest("CAM-ROLL-1", "SN-CR1", Condition.FAIR, null, true,
                        InventoryStatus.AVAILABLE, "Track cam")).id();

        long maintId = maintenanceService.createMaintenanceRequest(
                owner.getEmail(),
                new CreateMaintenanceRequest(eqId, assetId, 1, InventoryStatus.AVAILABLE,
                        "Shutter stick", Condition.FAIR, null, new BigDecimal("100.00"))
        ).id();

        long movementsBefore = movementRepository.countByEquipmentId(eqId);

        try {
            txTemplate.executeWithoutResult(status -> {
                maintenanceService.completeMaintenance(
                        maintId,
                        owner.getEmail(),
                        new CompleteMaintenanceRequest(new BigDecimal("450.00"), "Should rollback", Condition.GOOD, null)
                );
                throw new RuntimeException("Simulated mid-transaction crash");
            });
        } catch (RuntimeException expected) {
            assertThat(expected.getMessage()).contains("Simulated mid-transaction crash");
        }

        assertThat(maintenanceRepository.findById(maintId).orElseThrow().getStatus())
                .isEqualTo(MaintenanceStatus.OPEN);
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isZero();
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getMaintenanceQuantity()).isEqualTo(1);
        assertThat(assetRepository.findById(assetId).orElseThrow().getStatus()).isEqualTo(InventoryStatus.MAINTENANCE);
        assertThat(movementRepository.countByEquipmentId(eqId)).isEqualTo(movementsBefore);
    }

    private List<HttpResult> runConcurrently(int threads, IntTask task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Future<HttpResult>> futures = new ArrayList<>(threads);
        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                Callable<HttpResult> worker = () -> {
                    ready.countDown();
                    assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                    try {
                        return task.run(idx);
                    } finally {
                        done.countDown();
                    }
                };
                futures.add(pool.submit(worker));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(done.await(20, TimeUnit.SECONDS))
                    .as("Concurrent maintenance requests must finish without deadlocks")
                    .isTrue();

            List<HttpResult> results = new ArrayList<>(threads);
            for (Future<HttpResult> f : futures) {
                results.add(f.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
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
        user.setFullName(role.name() + " Maint Concurrency");
        user.setEmail("mconc-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed-password");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(AccountStatus.ACTIVE);
        user.setInstitutionName("ProtoPool Maint Conc Lab");
        User saved = userRepository.saveAndFlush(user);
        trackedUserIds.add(saved.getId());
        return saved;
    }

    private long createEquipment(User owner, String name, int quantity) {
        long id = equipmentService.create(owner.getEmail(), new Input(
                name, firstCategoryId(), "BrandM", "Model-MC",
                "Equipment listing created for maintenance concurrency integration test.",
                "Lab MC-101", quantity, Condition.GOOD,
                new BigDecimal("180.00"), null, null, Map.of("Voltage", "12V"), null
        )).id();
        trackedEquipmentIds.add(id);
        return id;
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
