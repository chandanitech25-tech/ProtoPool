package com.protopool.inventory;

import com.protopool.auth.service.JwtService;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.InventoryDtos.AddStockRequest;
import com.protopool.inventory.dto.InventoryDtos.RegisterAssetRequest;
import com.protopool.inventory.dto.InventoryDtos.UpdateThresholdRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CreateMaintenanceRequest;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.service.CsvExportService;
import com.protopool.inventory.service.InventoryService;
import com.protopool.inventory.service.MaintenanceService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
class CsvExportAndSecurityTest {

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private InventoryService inventoryService;
    @Autowired private MaintenanceService maintenanceService;
    @Autowired private JwtService jwtService;
    @Autowired private TransactionTemplate txTemplate;
    @Autowired private EntityManager em;

    private final List<Long> trackedEqIds = new ArrayList<>();
    private final List<Long> trackedUserIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        List<Long> eqIds = new ArrayList<>(trackedEqIds);
        List<Long> userIds = new ArrayList<>(trackedUserIds);
        trackedEqIds.clear();
        trackedUserIds.clear();

        if (eqIds.isEmpty() && userIds.isEmpty()) return;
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
    void formulaSanitizerNeutralizesAllSpreadsheetTriggers() {
        assertThat(CsvExportService.sanitizeCell("=1+1")).isEqualTo("\"'=1+1\"");
        assertThat(CsvExportService.sanitizeCell("+cmd|' /C calc'!A0")).isEqualTo("\"'+cmd|' /C calc'!A0\"");
        assertThat(CsvExportService.sanitizeCell("-2+3")).isEqualTo("\"'-2+3\"");
        assertThat(CsvExportService.sanitizeCell("@SUM(A1:A2)")).isEqualTo("\"'@SUM(A1:A2)\"");
        assertThat(CsvExportService.sanitizeCell("\t=1+1")).isEqualTo("\"'\t=1+1\"");
        assertThat(CsvExportService.sanitizeCell(-5)).isEqualTo("\"-5\"");
        assertThat(CsvExportService.sanitizeCell("Quoted \"OK\"\nLine2")).isEqualTo("\"Quoted \"\"OK\"\" Line2\"");
    }

    @Test
    void csvExportEndpointsReturnCompleteFilteredSanitizedDataWithoutCredentials() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User otherOwner = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User pendingOwner = createUser(Role.OWNER, VerificationStatus.PENDING, AccountStatus.ACTIVE);

        long eqId = createEquipment(owner, "Exported Stepper Rig", 3);
        long otherEqId = createEquipment(otherOwner, "Secret Competitor Rig", 2);

        // Formula-injection payloads in reason, asset notes, and maintenance issue
        inventoryService.addStock(eqId, owner.getEmail(), new AddStockRequest(2, "+IMPORTXML('http://evil')", null));
        inventoryService.updateThreshold(eqId, owner.getEmail(), new UpdateThresholdRequest(5, null));
        var asset = inventoryService.registerAsset(eqId, owner.getEmail(),
                new RegisterAssetRequest("EXP-01", "-SERIAL-99", Condition.GOOD,
                        "=HYPERLINK(\"http://evil\")", true, InventoryStatus.AVAILABLE, "@AuditNote"));
        maintenanceService.createMaintenanceRequest(owner.getEmail(),
                new CreateMaintenanceRequest(eqId, asset.id(), 1, InventoryStatus.AVAILABLE,
                        "=SUM(1,2) connector damage", Condition.FAIR, "-notes", new BigDecimal("175.00")));

        String token = bearer(owner);

        // 1. Inventory CSV (contains owner data, formula-neutralized, no otherOwner row, no emails/hashes)
        String invCsv = fetchCsv("/api/v1/owner/inventory/export", token, "protopool-inventory.csv");
        assertThat(invCsv).contains("Exported Stepper Rig");
        assertThat(invCsv).doesNotContain("Secret Competitor Rig");
        assertThat(invCsv).doesNotContain(owner.getEmail());
        assertThat(invCsv).doesNotContain("secret-hash");

        // 2. Low-stock CSV
        String lowCsv = fetchCsv("/api/v1/owner/inventory/low-stock/export", token, "protopool-low-stock.csv");
        assertThat(lowCsv).contains("Exported Stepper Rig");

        // 3. Assets CSV (verifies formula escaping in serialNumber and notes)
        String assetCsv = fetchCsv("/api/v1/owner/inventory/assets/export?equipmentId=" + eqId,
                token, "protopool-assets.csv");
        assertThat(assetCsv).contains("EXP-01");
        assertThat(assetCsv).contains("'-SERIAL-99");
        assertThat(assetCsv).contains("\"'=HYPERLINK");

        // 4. Movements CSV (verifies all movements returned and formula reasons sanitized)
        String moveCsv = fetchCsv("/api/v1/owner/inventory/movements/export", token, "protopool-movements.csv");
        assertThat(moveCsv).contains("'+IMPORTXML");
        assertThat(moveCsv).contains("'@AuditNote");
        assertThat(moveCsv).contains("MAINTENANCE_START");

        // 5. Maintenance CSV
        String maintCsv = fetchCsv("/api/v1/owner/maintenance/export?status=OPEN",
                token, "protopool-maintenance.csv");
        assertThat(maintCsv).contains("\"'=SUM(1,2) connector damage");
        assertThat(maintCsv).contains("'-notes");
        assertThat(maintCsv).contains("175.00");

        // 6. Security: anonymous 401, student 403, pending owner 403, cross-owner 404
        for (String endpoint : new String[]{
                "/api/v1/owner/inventory/export",
                "/api/v1/owner/inventory/low-stock/export",
                "/api/v1/owner/inventory/assets/export",
                "/api/v1/owner/inventory/movements/export",
                "/api/v1/owner/maintenance/export"
        }) {
            mvc.perform(get(endpoint)).andExpect(status().isUnauthorized());
            mvc.perform(get(endpoint).header(AUTHORIZATION, bearer(student))).andExpect(status().isForbidden());
            mvc.perform(get(endpoint).header(AUTHORIZATION, bearer(pendingOwner))).andExpect(status().isForbidden());
        }

        mvc.perform(get("/api/v1/owner/inventory/" + otherEqId + "/assets/export").header(AUTHORIZATION, token))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/owner/inventory/" + otherEqId + "/movements/export").header(AUTHORIZATION, token))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/owner/maintenance/export")
                        .header(AUTHORIZATION, token)
                        .param("equipmentId", String.valueOf(otherEqId)))
                .andExpect(status().isNotFound());
    }

    private String fetchCsv(String uri, String bearerToken, String expectedFilename) throws Exception {
        MvcResult pending = mvc.perform(get(uri).header(AUTHORIZATION, bearerToken))
                .andExpect(request().asyncStarted())
                .andReturn();
        return mvc.perform(asyncDispatch(pending))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", Matchers.containsString("text/csv")))
                .andExpect(header().string("Content-Disposition", Matchers.containsString(expectedFilename)))
                .andReturn().getResponse().getContentAsString();
    }

    private User createUser(Role role, VerificationStatus verif, AccountStatus status) {
        User user = new User();
        user.setFullName(role.name() + " Export Custodian");
        user.setEmail("csv-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("secret-hash-" + UUID.randomUUID());
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(status);
        user.setInstitutionName("ProtoPool Export Lab");
        User saved = userRepository.saveAndFlush(user);
        trackedUserIds.add(saved.getId());
        return saved;
    }

    private long createEquipment(User owner, String name, int quantity) {
        long id = equipmentService.create(owner.getEmail(), new Input(
                name, firstCategoryId(), "BrandE", "Model-E",
                "Equipment listing created for CSV export verification.",
                "Lab E-101", quantity, Condition.GOOD,
                new BigDecimal("110.00"), null, null, Map.of("Voltage", "5V"), null
        )).id();
        trackedEqIds.add(id);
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
}
