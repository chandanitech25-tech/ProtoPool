package com.protopool.inventory;

import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentDtos.Result;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.InventoryDtos;
import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.model.InventoryMovement;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.MaintenanceRecord;
import com.protopool.inventory.model.MaintenanceStatus;
import com.protopool.inventory.model.MovementType;
import com.protopool.inventory.model.TrackingMode;
import com.protopool.inventory.repository.EquipmentAssetRepository;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.repository.InventoryMovementRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class InventoryFoundationTest {

    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private EquipmentAssetRepository assetRepository;
    @Autowired private InventoryMovementRepository movementRepository;
    @Autowired private MaintenanceRecordRepository maintenanceRepository;
    @Autowired private EntityManager em;

    @Test
    void inventoryModelsPersistDerivedTotalsAssetsMovementsAndMaintenance() {
        User owner = createVerifiedOwner();
        Result listingResult = createSampleListing(owner, "RPLIDAR A2M8", 4);
        EquipmentListing listing = em.find(EquipmentListing.class, listingResult.id());

        EquipmentInventory inv = inventoryRepository.findById(listing.getId()).orElseThrow();
        inv.setAvailableQuantity(2);
        inv.setReservedQuantity(1);
        inv.setMaintenanceQuantity(1);
        inv.setRetiredQuantity(1);
        inv.setLowStockThreshold(2);
        inv.setTrackingMode(TrackingMode.HYBRID);
        EquipmentInventory savedInv = inventoryRepository.saveAndFlush(inv);

        assertThat(savedInv.getEquipmentId()).isEqualTo(listing.getId());
        assertThat(savedInv.getTotalActiveQuantity()).isEqualTo(4);
        assertThat(savedInv.getTotalQuantity()).isEqualTo(5);
        assertThat(savedInv.isLowStock()).isTrue();

        var snapshot = InventoryDtos.InventorySnapshot.from(savedInv);
        assertThat(snapshot.equipmentName()).isEqualTo("RPLIDAR A2M8");
        assertThat(snapshot.lowStock()).isTrue();
        assertThat(inventoryRepository.findLowStockByOwnerId(owner.getId())).hasSize(1);

        EquipmentAsset asset = new EquipmentAsset();
        asset.setEquipment(listing);
        asset.setAssetCode("PP-LIDAR-001");
        asset.setSerialNumber("SN-998877");
        asset.setStatus(InventoryStatus.AVAILABLE);
        asset.setCondition(Condition.NEW);
        EquipmentAsset savedAsset = assetRepository.saveAndFlush(asset);

        assertThat(assetRepository.existsByAssetCodeIgnoreCase("pp-lidar-001")).isTrue();
        assertThat(assetRepository.countByEquipmentIdAndStatus(listing.getId(), InventoryStatus.AVAILABLE)).isEqualTo(1);

        InventoryMovement movement = new InventoryMovement();
        movement.setEquipment(listing);
        movement.setAsset(savedAsset);
        movement.setMovementType(MovementType.ASSET_REGISTER);
        movement.setPreviousStatus(null);
        movement.setNewStatus(InventoryStatus.AVAILABLE);
        movement.setQuantityDelta(1);
        movement.setAvailableAfter(2);
        movement.setReason("Registered initial serialized LiDAR unit");
        movement.setPerformedBy(owner);
        movementRepository.saveAndFlush(movement);

        var pagedMovements = movementRepository.findByEquipmentIdOrderByCreatedAtDescIdDesc(
                listing.getId(), PageRequest.of(0, 10));
        assertThat(pagedMovements.getTotalElements()).isEqualTo(2);
        assertThat(InventoryDtos.MovementView.from(pagedMovements.getContent().getFirst()).assetCode())
                .isEqualTo("PP-LIDAR-001");

        MaintenanceRecord maint = new MaintenanceRecord();
        maint.setEquipment(listing);
        maint.setAsset(savedAsset);
        maint.setReportedBy(owner);
        maint.setQuantity(1);
        maint.setSourceStatus(InventoryStatus.AVAILABLE);
        maint.setStatus(MaintenanceStatus.OPEN);
        maint.setIssueDescription("Optical window calibration drift");
        maint.setMaintenanceCost(new BigDecimal("450.00"));
        MaintenanceRecord savedMaint = maintenanceRepository.saveAndFlush(maint);

        assertThat(maintenanceRepository.countByEquipmentOwnerIdAndStatusIn(
                owner.getId(), List.of(MaintenanceStatus.OPEN, MaintenanceStatus.IN_PROGRESS))).isEqualTo(1);
        assertThat(InventoryDtos.MaintenanceView.from(savedMaint).maintenanceCost())
                .isEqualByComparingTo("450.00");
    }

    @Test
    void databaseConstraintsRejectDuplicateAssetCodesAndNegativeQuantities() {
        User owner = createVerifiedOwner();
        Result listingResult = createSampleListing(owner, "ESP32-S3 Kit", 2);
        EquipmentListing listing = em.find(EquipmentListing.class, listingResult.id());

        EquipmentAsset first = new EquipmentAsset();
        first.setEquipment(listing);
        first.setAssetCode("PP-UNIQUE-42");
        assetRepository.saveAndFlush(first);

        EquipmentAsset duplicate = new EquipmentAsset();
        duplicate.setEquipment(listing);
        duplicate.setAssetCode("PP-UNIQUE-42");
        assertThatThrownBy(() -> assetRepository.saveAndFlush(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);
        em.clear();

        EquipmentInventory badInv = inventoryRepository.findById(listingResult.id()).orElseThrow();
        badInv.setAvailableQuantity(-1);
        assertThatThrownBy(() -> inventoryRepository.saveAndFlush(badInv))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private User createVerifiedOwner() {
        User user = new User();
        user.setFullName("Inventory Lab Lead");
        user.setEmail("inv-owner-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed-placeholder");
        user.setRole(Role.OWNER);
        user.setAccountStatus(AccountStatus.ACTIVE);
        user.setVerificationStatus(VerificationStatus.VERIFIED);
        user.setInstitutionName("NIT Robotics Lab");
        return userRepository.saveAndFlush(user);
    }

    private Result createSampleListing(User owner, String name, int quantity) {
        EquipmentCategory cat = em.createQuery("SELECT c FROM EquipmentCategory c ORDER BY c.id", EquipmentCategory.class)
                .setMaxResults(1)
                .getSingleResult();
        return equipmentService.create(owner.getEmail(), new Input(
                name, cat.getId(), "ProtoBrand", "M1",
                "Hardware unit for Phase 4A database foundation verification.",
                "Lab 101", quantity, Condition.GOOD,
                new BigDecimal("100.00"), new BigDecimal("500.00"), new BigDecimal("2500.00"),
                Map.of("Voltage", "5V"), null
        ));
    }
}
