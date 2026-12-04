package com.protopool.inventory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.InventoryDtos.RegisterAssetRequest;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.repository.EquipmentAssetRepository;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.repository.InventoryMovementRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.inventory.service.InventoryService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Transactional
class MaintenanceManagementIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private InventoryService inventoryService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private EquipmentAssetRepository assetRepository;
    @Autowired private InventoryMovementRepository movementRepository;
    @Autowired private MaintenanceRecordRepository maintenanceRepository;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper json;
    @Autowired private EntityManager em;

    @Test
    void serializedMaintenanceLifecycleUpdatesStockAssetConditionCostAndBlocksBypass() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        String token = bearer(owner);
        long eqId = createEquipment(owner, "Saleae Logic Pro 16", 2);

        long assetId = inventoryService.registerAsset(eqId, owner.getEmail(),
                new RegisterAssetRequest("LOGIC-01", "SN-L01", Condition.GOOD, "Primary unit", true,
                        InventoryStatus.AVAILABLE, "Track unit")).id();

        // Create serialized maintenance request from AVAILABLE with estimated cost & notes
        String createResp = mvc.perform(post("/api/v1/owner/maintenance")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "equipmentId": %d,
                                  "assetId": %d,
                                  "sourceStatus": "AVAILABLE",
                                  "issueDescription": "USB-C port loose under load",
                                  "condition": "FAIR",
                                  "notes": "Scheduled solder rework",
                                  "estimatedCost": 450.00
                                }
                                """.formatted(eqId, assetId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("OPEN"))
                .andExpect(jsonPath("$.data.currency").value("INR"))
                .andExpect(jsonPath("$.data.maintenanceCost").value(450.00))
                .andExpect(jsonPath("$.data.equipmentCondition").value("FAIR"))
                .andReturn().getResponse().getContentAsString();
        long maintId = json.readTree(createResp).at("/data/id").asLong();

        // Stock moved atomically to MAINTENANCE; listing reflects reduced available quantity (1)
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isEqualTo(1);
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getMaintenanceQuantity()).isEqualTo(1);
        assertThat(assetRepository.findById(assetId).orElseThrow().getStatus()).isEqualTo(InventoryStatus.MAINTENANCE);

        // Duplicate active maintenance on same serialized asset rejected -> 409 Conflict
        mvc.perform(post("/api/v1/owner/maintenance")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "equipmentId": %d,
                                  "assetId": %d,
                                  "sourceStatus": "MAINTENANCE",
                                  "issueDescription": "Duplicate ticket attempt"
                                }
                                """.formatted(eqId, assetId)))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/owner/maintenance")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "equipmentId": %d,
                                  "assetId": %d,
                                  "sourceStatus": "AVAILABLE",
                                  "issueDescription": "Duplicate ticket attempt"
                                }
                                """.formatted(eqId, assetId)))
                .andExpect(status().isConflict());

        // Generic adjust endpoint MUST NOT bypass active maintenance record for this serialized asset
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"MAINTENANCE\",\"toStatus\":\"AVAILABLE\",\"assetId\":" + assetId + ",\"reason\":\"Attempt bypass\"}"))
                .andExpect(status().isBadRequest());

        // Start maintenance -> IN_PROGRESS
        mvc.perform(post("/api/v1/owner/maintenance/" + maintId + "/start")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"notes\":\"Bench disassembly in progress\",\"estimatedCost\":520.00,\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.data.startedAt").isNotEmpty());

        // Stale optimistic version rejected -> 409 Conflict
        mvc.perform(patch("/api/v1/owner/maintenance/" + maintId + "/progress")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"notes\":\"Stale version update\",\"version\":0}"))
                .andExpect(status().isConflict());

        // Valid progress update & negative cost rejection
        mvc.perform(patch("/api/v1/owner/maintenance/" + maintId + "/progress")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"maintenanceCost\":-10.00,\"version\":1}"))
                .andExpect(status().isBadRequest());

        mvc.perform(patch("/api/v1/owner/maintenance/" + maintId + "/progress")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"notes\":\"Replaced Type-C receptacle\",\"maintenanceCost\":610.50,\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maintenanceCost").value(610.50));

        // IN_PROGRESS request cannot be cancelled directly
        mvc.perform(post("/api/v1/owner/maintenance/" + maintId + "/cancel")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"reason\":\"Cannot cancel mid-repair\"}"))
                .andExpect(status().isBadRequest());

        // Complete maintenance -> COMPLETED, asset restored to AVAILABLE with updated GOOD condition & actual INR cost
        mvc.perform(post("/api/v1/owner/maintenance/" + maintId + "/complete")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "maintenanceCost": 675.25,
                                  "resolutionNotes": "Port resoldered and continuity verified",
                                  "condition": "GOOD",
                                  "version": 2
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.maintenanceCost").value(675.25))
                .andExpect(jsonPath("$.data.equipmentCondition").value("GOOD"))
                .andExpect(jsonPath("$.data.completedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.completedByName").isNotEmpty());

        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isEqualTo(2);
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getMaintenanceQuantity()).isZero();
        assertThat(assetRepository.findById(assetId).orElseThrow().getStatus()).isEqualTo(InventoryStatus.AVAILABLE);
        assertThat(assetRepository.findById(assetId).orElseThrow().getCondition()).isEqualTo(Condition.GOOD);

        // Repeated completion rejected
        mvc.perform(post("/api/v1/owner/maintenance/" + maintId + "/complete")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void bulkMaintenanceCancellationRestoresSourceStatusAndRetireMovesToRetiredAndComputesInrSummary() throws Exception {
        User club = createUser(Role.CLUB_ADMIN, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        String token = bearer(club);
        long eqId = createEquipment(club, "Brushless ESC Pack", 5);

        // First damage 2 units directly via inventory so 2 units are DAMAGED, 3 AVAILABLE
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"AVAILABLE\",\"toStatus\":\"DAMAGED\",\"quantity\":2,\"reason\":\"Moisture check\"}"))
                .andExpect(status().isOk());

        // Request exceeding eligible bulk DAMAGED stock (>2) rejected
        mvc.perform(post("/api/v1/owner/maintenance")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "equipmentId": %d,
                                  "quantity": 3,
                                  "sourceStatus": "DAMAGED",
                                  "issueDescription": "Exceeds damaged count"
                                }
                                """.formatted(eqId)))
                .andExpect(status().isBadRequest());

        // Request 2 units from DAMAGED -> cancel restores to DAMAGED (NOT AVAILABLE!)
        String cancelMaint = mvc.perform(post("/api/v1/owner/maintenance")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "equipmentId": %d,
                                  "quantity": 2,
                                  "sourceStatus": "DAMAGED",
                                  "issueDescription": "MOSFET check requested"
                                }
                                """.formatted(eqId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long cancelId = json.readTree(cancelMaint).at("/data/id").asLong();

        // Generic bulk adjust MUST NOT steal those 2 maintenance units while record is OPEN
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"MAINTENANCE\",\"toStatus\":\"AVAILABLE\",\"quantity\":1,\"reason\":\"Bypass check\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/owner/maintenance/" + cancelId + "/cancel")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"reason\":\"Spare parts unavailable for now\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));

        var invAfterCancel = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(invAfterCancel.getAvailableQuantity()).isEqualTo(3);
        assertThat(invAfterCancel.getDamagedQuantity()).isEqualTo(2);
        assertThat(invAfterCancel.getMaintenanceQuantity()).isZero();

        // Open 1 unit from AVAILABLE and RETIRE it with cost INR 350.00
        String retireMaint = mvc.perform(post("/api/v1/owner/maintenance")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "equipmentId": %d,
                                  "quantity": 1,
                                  "sourceStatus": "AVAILABLE",
                                  "issueDescription": "Burned voltage regulator beyond repair",
                                  "estimatedCost": 150.00
                                }
                                """.formatted(eqId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long retireId = json.readTree(retireMaint).at("/data/id").asLong();

        mvc.perform(post("/api/v1/owner/maintenance/" + retireId + "/retire")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"maintenanceCost\":350.00,\"resolutionNotes\":\"PCB charred, scrapped\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RETIRED"))
                .andExpect(jsonPath("$.data.maintenanceCost").value(350.00));

        var invAfterRetire = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(invAfterRetire.getAvailableQuantity()).isEqualTo(2);
        assertThat(invAfterRetire.getRetiredQuantity()).isEqualTo(1);
        assertThat(invAfterRetire.getMaintenanceQuantity()).isZero();

        // Filter, search, equipment history, and INR summary verification
        mvc.perform(get("/api/v1/owner/maintenance")
                        .header(AUTHORIZATION, token)
                        .param("status", "RETIRED")
                        .param("q", "regulator"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(retireId));

        mvc.perform(get("/api/v1/owner/maintenance/equipment/" + eqId)
                        .header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));

        mvc.perform(get("/api/v1/owner/maintenance/summary")
                        .header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalRecords").value(2))
                .andExpect(jsonPath("$.data.retiredCount").value(1))
                .andExpect(jsonPath("$.data.cancelledCount").value(1))
                .andExpect(jsonPath("$.data.totalMaintenanceCost").value(350.00))
                .andExpect(jsonPath("$.data.currency").value("INR"));
    }

    @Test
    void unauthorizedRolesAndCrossOwnerCallersCannotAccessOrModifyMaintenance() throws Exception {
        User ownerA = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User ownerB = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User pendingOwner = createUser(Role.OWNER, VerificationStatus.PENDING, AccountStatus.ACTIVE);
        long eqId = createEquipment(ownerA, "Thermal Calibration Rig", 2);

        String createResp = mvc.perform(post("/api/v1/owner/maintenance")
                        .header(AUTHORIZATION, bearer(ownerA))
                        .contentType(APPLICATION_JSON)
                        .content("{\"equipmentId\":" + eqId + ",\"issueDescription\":\"Lens alignment check\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long maintId = json.readTree(createResp).at("/data/id").asLong();

        mvc.perform(get("/api/v1/owner/maintenance")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/owner/maintenance").header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/owner/maintenance").header(AUTHORIZATION, bearer(pendingOwner)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/owner/maintenance/" + maintId + "/complete")
                        .header(AUTHORIZATION, bearer(student))
                        .contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());

        // Cross-owner verified user cannot view or mutate Owner A's maintenance record or history
        String tokenB = bearer(ownerB);
        mvc.perform(get("/api/v1/owner/maintenance/" + maintId).header(AUTHORIZATION, tokenB))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/owner/maintenance/equipment/" + eqId).header(AUTHORIZATION, tokenB))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/owner/maintenance/" + maintId + "/start")
                        .header(AUTHORIZATION, tokenB).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/owner/maintenance/" + maintId + "/complete")
                        .header(AUTHORIZATION, tokenB).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/owner/maintenance/" + maintId + "/cancel")
                        .header(AUTHORIZATION, tokenB).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());

        assertThat(maintenanceRepository.findById(maintId)).isPresent();
    }

    private User createUser(Role role, VerificationStatus verif, AccountStatus status) {
        User user = new User();
        user.setFullName(role.name() + " Maint Custodian");
        user.setEmail("maint-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(status);
        user.setInstitutionName("ProtoPool Maint Lab");
        return userRepository.saveAndFlush(user);
    }

    private long createEquipment(User owner, String name, int quantity) {
        return equipmentService.create(owner.getEmail(), new Input(
                name, firstCategoryId(), "BrandM", "Model-M",
                "Equipment listing created for maintenance integration test.",
                "Lab M-202", quantity, Condition.GOOD,
                new BigDecimal("220.00"), null, null, Map.of("Power", "24V"), null
        )).id();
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
}
