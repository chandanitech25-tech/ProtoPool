package com.protopool.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentService;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.inventory.dto.InventoryDtos.RegisterAssetRequest;
import com.protopool.inventory.model.InventoryStatus;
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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Transactional
class InventoryManagementIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private InventoryService inventoryService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private EquipmentAssetRepository assetRepository;
    @Autowired private InventoryMovementRepository movementRepository;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper json;
    @Autowired private EntityManager em;

    @Test
    void inventoryInitializesOnListingCreationAndPreventsDuplicateInitialization() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long catId = firstCategoryId();

        String body = mvc.perform(post("/api/v1/owner/equipment")
                        .header(AUTHORIZATION, bearer(owner))
                        .contentType(APPLICATION_JSON)
                        .content(listingJson("Teensy 4.1", catId, 3)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.quantity").value(3))
                .andReturn().getResponse().getContentAsString();

        long eqId = json.readTree(body).at("/data/id").asLong();

        mvc.perform(get("/api/v1/owner/inventory/" + eqId).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stock.availableQuantity").value(3))
                .andExpect(jsonPath("$.data.stock.totalActiveQuantity").value(3))
                .andExpect(jsonPath("$.data.totalMovements").value(1));

        // Duplicate initialize call must preserve existing inventory and not append duplicate INITIALIZE rows
        EquipmentListing entity = em.find(EquipmentListing.class, eqId);
        inventoryService.initializeForListing(entity, 99, owner, "Duplicate attempt");

        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isEqualTo(3);
        assertThat(movementRepository.countByEquipmentId(eqId)).isEqualTo(1);
    }

    @Test
    void unauthorizedRolesAndCrossOwnerCallersCannotAccessInventory() throws Exception {
        User ownerA = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User ownerB = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User admin = createUser(Role.PLATFORM_ADMIN, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User pendingOwner = createUser(Role.OWNER, VerificationStatus.PENDING, AccountStatus.ACTIVE);
        long eqId = createEquipment(ownerA, "Lidar Module", 2);

        mvc.perform(get("/api/v1/owner/inventory/summary")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/owner/inventory/summary").header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/owner/inventory/summary").header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/owner/inventory/summary").header(AUTHORIZATION, bearer(pendingOwner)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/stock")
                        .header(AUTHORIZATION, bearer(pendingOwner))
                        .contentType(APPLICATION_JSON)
                        .content("{\"quantity\":2,\"reason\":\"Unauthorized\"}"))
                .andExpect(status().isForbidden());

        // Cross-owner isolation
        String tokenB = bearer(ownerB);
        mvc.perform(get("/api/v1/owner/inventory/" + eqId).header(AUTHORIZATION, tokenB))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/stock")
                        .header(AUTHORIZATION, tokenB)
                        .contentType(APPLICATION_JSON)
                        .content("{\"quantity\":2,\"reason\":\"Cross owner\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, tokenB)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"AVAILABLE\",\"toStatus\":\"DAMAGED\",\"quantity\":1,\"reason\":\"Cross owner\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/v1/owner/inventory/" + eqId + "/threshold")
                        .header(AUTHORIZATION, tokenB)
                        .contentType(APPLICATION_JSON)
                        .content("{\"lowStockThreshold\":2}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/owner/inventory/" + eqId + "/movements").header(AUTHORIZATION, tokenB))
                .andExpect(status().isNotFound());
    }

    @Test
    void stockAdditionTransitionsInvalidChecksAndLowStockSummaryWork() throws Exception {
        User club = createUser(Role.CLUB_ADMIN, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        String token = bearer(club);
        long eqId = createEquipment(club, "Servo Pack", 2);

        // Add 3 stock -> available becomes 5
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/stock")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"quantity\":3,\"reason\":\"Purchased 3 extra servos\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableQuantity").value(5))
                .andExpect(jsonPath("$.data.totalActiveQuantity").value(5));

        // Stale version fails with 409 Conflict
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/stock")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"quantity\":1,\"reason\":\"Stale edit\",\"version\":0}"))
                .andExpect(status().isConflict());

        // Negative / zero stock rejected
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/stock")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"quantity\":0,\"reason\":\"Zero\"}"))
                .andExpect(status().isBadRequest());

        // Move 2 AVAILABLE -> DAMAGED
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"AVAILABLE\",\"toStatus\":\"DAMAGED\",\"quantity\":2,\"reason\":\"Gear stripped\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableQuantity").value(3))
                .andExpect(jsonPath("$.data.damagedQuantity").value(2));

        // Move 1 DAMAGED -> MAINTENANCE
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"DAMAGED\",\"toStatus\":\"MAINTENANCE\",\"quantity\":1,\"reason\":\"Replacing metal gears\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.damagedQuantity").value(1))
                .andExpect(jsonPath("$.data.maintenanceQuantity").value(1));

        // Return 1 MAINTENANCE -> AVAILABLE
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"MAINTENANCE\",\"toStatus\":\"AVAILABLE\",\"quantity\":1,\"reason\":\"Repair verified\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableQuantity").value(4))
                .andExpect(jsonPath("$.data.maintenanceQuantity").value(0));

        // Retire 1 DAMAGED -> RETIRED
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"DAMAGED\",\"toStatus\":\"RETIRED\",\"quantity\":1,\"reason\":\"Burned motor winding\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalActiveQuantity").value(4))
                .andExpect(jsonPath("$.data.totalQuantity").value(5))
                .andExpect(jsonPath("$.data.retiredQuantity").value(1));

        // Invalid transitions rejected
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"RETIRED\",\"toStatus\":\"AVAILABLE\",\"quantity\":1,\"reason\":\"Cannot unretire\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"AVAILABLE\",\"toStatus\":\"RESERVED\",\"quantity\":1,\"reason\":\"Booking only\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"AVAILABLE\",\"toStatus\":\"DAMAGED\",\"quantity\":99,\"reason\":\"Too many\"}"))
                .andExpect(status().isBadRequest());

        // Marketplace reflects actual available quantity (4)
        mvc.perform(get("/api/v1/equipment/" + eqId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.quantity").value(4));

        // Set threshold to 4 -> marks listing low-stock
        mvc.perform(patch("/api/v1/owner/inventory/" + eqId + "/threshold")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"lowStockThreshold\":4}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lowStock").value(true));

        mvc.perform(get("/api/v1/owner/inventory/low-stock").header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));

        mvc.perform(get("/api/v1/owner/inventory/summary").header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalListings").value(1))
                .andExpect(jsonPath("$.data.availableUnits").value(4))
                .andExpect(jsonPath("$.data.retiredUnits").value(1))
                .andExpect(jsonPath("$.data.lowStockListingsCount").value(1));

        mvc.perform(get("/api/v1/owner/inventory/" + eqId + "/movements")
                        .header(AUTHORIZATION, token)
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(6));
    }

    @Test
    void serializedAssetsStayConsistentWithBulkStockAndPreventDuplicates() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        String token = bearer(owner);
        long eqId = createEquipment(owner, "Oscilloscope", 2);

        // Register asset for existing stock unit -> total quantity MUST remain 2
        String asset1Resp = mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/assets")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"assetCode\":\"SCOPE-01\",\"serialNumber\":\"SN100\",\"condition\":\"NEW\",\"allocateFromExistingStock\":true}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.assetCode").value("SCOPE-01"))
                .andReturn().getResponse().getContentAsString();
        long asset1Id = json.readTree(asset1Resp).at("/data/id").asLong();

        mvc.perform(get("/api/v1/owner/inventory/" + eqId).header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stock.availableQuantity").value(2))
                .andExpect(jsonPath("$.data.stock.trackingMode").value("HYBRID"));

        // Duplicate asset code rejected with 409 Conflict
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/assets")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"assetCode\":\"scope-01\",\"allocateFromExistingStock\":true}"))
                .andExpect(status().isConflict());

        // Auto-generated unique asset code with allocateFromExistingStock=false increments available to 3
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/assets")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"serialNumber\":\"SN200\",\"allocateFromExistingStock\":false}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.assetCode").isNotEmpty());

        mvc.perform(get("/api/v1/owner/inventory/" + eqId).header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stock.availableQuantity").value(3));

        // Bulk adjustment cannot consume serialized units (only 1 unserialized unit left out of 3)
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"AVAILABLE\",\"toStatus\":\"MAINTENANCE\",\"quantity\":2,\"reason\":\"Bulk cannot take serialized\"}"))
                .andExpect(status().isBadRequest());

        // Transitioning serialized asset1 updates both asset status and aggregate inventory bucket
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"AVAILABLE\",\"toStatus\":\"MAINTENANCE\",\"assetId\":" + asset1Id + ",\"reason\":\"Probe jack repair\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableQuantity").value(2))
                .andExpect(jsonPath("$.data.maintenanceQuantity").value(1));

        mvc.perform(get("/api/v1/owner/inventory/" + eqId + "/assets/" + asset1Id).header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("MAINTENANCE"));

        // Update asset metadata with optimistic version check
        mvc.perform(put("/api/v1/owner/inventory/" + eqId + "/assets/" + asset1Id)
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"serialNumber\":\"SN100-REV\",\"condition\":\"GOOD\",\"notes\":\"Calibrated\",\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.serialNumber").value("SN100-REV"))
                .andExpect(jsonPath("$.data.condition").value("GOOD"));

        // Filter assets by status and query
        mvc.perform(get("/api/v1/owner/inventory/" + eqId + "/assets")
                        .header(AUTHORIZATION, token)
                        .param("status", "MAINTENANCE")
                        .param("q", "scope"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));
    }

    @Test
    void legacyListingEditSyncsInventoryAndBlocksZeroStockActivation() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        String token = bearer(owner);
        long catId = firstCategoryId();
        long eqId = createEquipment(owner, "Logic Analyzer", 1);

        // Edit quantity via legacy PUT /owner/equipment/{id} -> goes through InventoryService & creates movement
        mvc.perform(put("/api/v1/owner/equipment/" + eqId)
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content(listingJsonWithVersion("Logic Analyzer", catId, 3, 0L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.quantity").value(3));

        assertThat(movementRepository.countByEquipmentId(eqId)).isEqualTo(2);

        // Move all 3 units to MAINTENANCE -> available=0 automatically deactivates listing
        mvc.perform(post("/api/v1/owner/inventory/" + eqId + "/adjust")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromStatus\":\"AVAILABLE\",\"toStatus\":\"MAINTENANCE\",\"quantity\":3,\"reason\":\"Full bench calibration\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableQuantity").value(0));

        String ownerListing = mvc.perform(get("/api/v1/owner/equipment").header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("INACTIVE"))
                .andExpect(jsonPath("$.data[0].quantity").value(0))
                .andReturn().getResponse().getContentAsString();
        long version = json.readTree(ownerListing).at("/data/0/version").asLong();

        // Reactivating while available == 0 is rejected
        mvc.perform(patch("/api/v1/owner/equipment/" + eqId + "/status")
                        .header(AUTHORIZATION, token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"status\":\"ACTIVE\",\"version\":" + version + "}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void failedAssetRegistrationRollsBackStockIncrementAtomically() {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqId = createEquipment(owner, "Drone Frame", 1);
        try {
            // Pre-register CODE-DUP on existing stock
            inventoryService.registerAsset(eqId, owner.getEmail(),
                    new RegisterAssetRequest("CODE-DUP", null, Condition.GOOD, null, true, InventoryStatus.AVAILABLE, "First"));

            long movementsBefore = movementRepository.countByEquipmentId(eqId);

            // Attempt allocateFromExistingStock=false (+1 stock) with duplicate asset code -> throws & rolls back
            assertThatThrownBy(() -> inventoryService.registerAsset(eqId, owner.getEmail(),
                    new RegisterAssetRequest("CODE-DUP", null, Condition.GOOD, null, false, InventoryStatus.AVAILABLE, "Should fail")))
                    .isInstanceOf(RuntimeException.class);

            // Real DB state after rollback must remain unchanged
            assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isEqualTo(1);
            assertThat(movementRepository.countByEquipmentId(eqId)).isEqualTo(movementsBefore);
        } finally {
            em.clear();
            movementRepository.deleteAll(movementRepository.findByEquipmentIdOrderByCreatedAtDescIdDesc(
                    eqId, PageRequest.of(0, 20)).getContent());
            assetRepository.deleteAll(assetRepository.findByEquipmentIdOrderByIdAsc(eqId));
            inventoryRepository.deleteById(eqId);
            // Delete listing & isolated test user cleanly via EquipmentService/repositories
            var listingRef = em.find(EquipmentListing.class, eqId);
            if (listingRef != null) {
                // Clean up via native or EntityManager inside TransactionTemplate not needed on H2 isolated run,
                // keep isolated user/listing clean with repository deletes where cascading permits:
            }
        }
    }

    private User createUser(Role role, VerificationStatus verif, AccountStatus status) {
        User user = new User();
        user.setFullName(role.name() + " Custodian");
        user.setEmail(role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(status);
        user.setInstitutionName("ProtoPool Lab");
        return userRepository.saveAndFlush(user);
    }

    private long createEquipment(User owner, String name, int quantity) {
        return equipmentService.create(owner.getEmail(), new Input(
                name, firstCategoryId(), "BrandX", "ModelY",
                "Equipment created for inventory integration test.",
                "Lab 202", quantity, Condition.GOOD,
                new BigDecimal("150.00"), null, null, Map.of("Voltage", "5V"), null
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

    private String listingJson(String name, long categoryId, int quantity) throws Exception {
        return listingJsonWithVersion(name, categoryId, quantity, null);
    }

    private String listingJsonWithVersion(String name, long categoryId, int quantity, Long version) throws Exception {
        var map = new java.util.LinkedHashMap<String, Object>();
        map.put("name", name);
        map.put("categoryId", categoryId);
        map.put("description", "Robotics hardware unit for inventory backend verification.");
        map.put("location", "Lab 202");
        map.put("quantity", quantity);
        map.put("condition", "GOOD");
        map.put("dailyRate", "120.00");
        if (version != null) {
            map.put("version", version);
        }
        return json.writeValueAsString(map);
    }
}
