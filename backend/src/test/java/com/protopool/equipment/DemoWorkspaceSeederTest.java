package com.protopool.equipment;

import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.WaitlistQueueRepository;
import com.protopool.engineering.repository.ProjectPlanRepository;
import com.protopool.inventory.model.MaintenanceStatus;
import com.protopool.inventory.repository.EquipmentAssetRepository;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.repository.InventoryMovementRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.user.model.Role;
import com.protopool.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "protopool.seed.demo-workspace=true")
@ActiveProfiles("test")
@Transactional
class DemoWorkspaceSeederTest {

    @Autowired private DemoWorkspaceSeeder seeder;
    @Autowired private UserRepository userRepository;
    @Autowired private Listings listings;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private EquipmentAssetRepository assetRepository;
    @Autowired private InventoryMovementRepository movementRepository;
    @Autowired private MaintenanceRecordRepository maintenanceRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private WaitlistQueueRepository waitlistQueueRepository;
    @Autowired private ProjectPlanRepository projectPlanRepository;

    @Test
    void demoWorkspaceSeederPopulatesIsolatedSampleEcosystemIdempotently() {
        var student = userRepository.findByEmailIgnoreCase(DemoWorkspaceSeeder.DEMO_STUDENT_EMAIL).orElseThrow();
        var owner = userRepository.findByEmailIgnoreCase(DemoWorkspaceSeeder.DEMO_OWNER_EMAIL).orElseThrow();
        assertThat(student.getRole()).isEqualTo(Role.STUDENT);
        assertThat(owner.getRole()).isEqualTo(Role.OWNER);
        assertThat(owner.requiresAdminVerification()).isTrue();

        var ownerListings = listings.findByOwnerIdOrderByIdDesc(owner.getId());
        assertThat(ownerListings).hasSize(3).allMatch(l -> l.sample);
        assertThat(ownerListings).extracting(l -> l.name, l -> l.category.getName())
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("Demo Digital Storage Oscilloscope", "Laboratory Equipment"),
                        org.assertj.core.groups.Tuple.tuple("Demo 360 LiDAR Scanner Kit", "Sensors"),
                        org.assertj.core.groups.Tuple.tuple("Demo ESP32 Telemetry Node Pack", "IoT Modules")
                );
        assertThat(inventoryRepository.findAllByOwnerId(owner.getId())).hasSize(3);
        assertThat(inventoryRepository.findLowStockByOwnerId(owner.getId())).isNotEmpty();

        var assets = assetRepository.searchOwnerAssets(owner.getId(), null, null, null, PageRequest.of(0, 20));
        assertThat(assets.getTotalElements()).isEqualTo(2);

        var maint = maintenanceRepository.findAllDetailedByOwnerId(owner.getId());
        assertThat(maint).hasSize(3);
        assertThat(maint).extracting("status").containsExactlyInAnyOrder(
                MaintenanceStatus.OPEN, MaintenanceStatus.IN_PROGRESS, MaintenanceStatus.COMPLETED
        );

        var movements = movementRepository.findByEquipmentOwnerIdOrderByCreatedAtDescIdDesc(
                owner.getId(), PageRequest.of(0, 30));
        assertThat(movements.getTotalElements()).isGreaterThanOrEqualTo(7);
        assertThat(bookingRepository.findAllByOwnerIdOrderByRequestedAtDescIdDesc(owner.getId())).hasSize(5);
        assertThat(waitlistQueueRepository.findByEquipmentOwnerIdOrderByJoinedAtDescIdDesc(owner.getId())).hasSize(1);
        assertThat(projectPlanRepository.findByStudentIdOrderByUpdatedAtDesc(student.getId())).hasSize(1);

        // Idempotency check
        seeder.run(new DefaultApplicationArguments());
        assertThat(listings.findByOwnerIdOrderByIdDesc(owner.getId())).hasSize(3);
        assertThat(maintenanceRepository.findAllDetailedByOwnerId(owner.getId())).hasSize(3);
        assertThat(bookingRepository.findAllByOwnerIdOrderByRequestedAtDescIdDesc(owner.getId())).hasSize(5);
    }
}
