package com.protopool.equipment;

import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentListing.Status;
import com.protopool.inventory.dto.InventoryDtos.RegisterAssetRequest;
import com.protopool.inventory.dto.InventoryDtos.UpdateThresholdRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CompleteMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CreateMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.StartMaintenanceRequest;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.service.InventoryService;
import com.protopool.inventory.service.MaintenanceService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

/**
 * Optional isolated showcase seeder for end-to-end demonstrations of
 * inventory, serialized assets, low-stock alerts, movements, and maintenance lifecycles.
 * Disabled by default; never runs in normal production unless explicitly enabled via
 * {@code protopool.seed.demo-workspace=true}. Never embeds hardcoded credentials.
 */
@Component
@ConditionalOnProperty(name = "protopool.seed.demo-workspace", havingValue = "true")
public class DemoWorkspaceSeeder implements ApplicationRunner {

    static final String DEMO_STUDENT_EMAIL = "demo-student@protopool.local";
    static final String DEMO_OWNER_EMAIL = "demo-owner@protopool.local";
    private static final Logger log = LoggerFactory.getLogger(DemoWorkspaceSeeder.class);

    private final UserRepository userRepository;
    private final Categories categories;
    private final Listings listings;
    private final PasswordEncoder passwordEncoder;
    private final InventoryService inventoryService;
    private final MaintenanceService maintenanceService;
    private final String optionalDemoPassword;

    DemoWorkspaceSeeder(
            UserRepository userRepository,
            Categories categories,
            Listings listings,
            PasswordEncoder passwordEncoder,
            InventoryService inventoryService,
            MaintenanceService maintenanceService,
            @Value("${PROTOPOOL_DEMO_PASSWORD:}") String optionalDemoPassword
    ) {
        this.userRepository = userRepository;
        this.categories = categories;
        this.listings = listings;
        this.passwordEncoder = passwordEncoder;
        this.inventoryService = inventoryService;
        this.maintenanceService = maintenanceService;
        this.optionalDemoPassword = optionalDemoPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        ensureDemoAccount(DEMO_STUDENT_EMAIL, "Demo Engineering Student", Role.STUDENT, "ProtoPool Demo College");
        User owner = ensureDemoAccount(DEMO_OWNER_EMAIL, "Demo Robotics Owner", Role.OWNER, "Demo Instrumentation Lab");

        if (!listings.findByOwnerIdOrderByIdDesc(owner.getId()).isEmpty()) {
            return;
        }

        EquipmentCategory defaultCategory = categories.findAllByOrderByNameAsc().stream()
                .findFirst()
                .orElse(null);
        if (defaultCategory == null) {
            return;
        }

        // 1. Sample equipment with serialized assets, low-stock threshold, and IN_PROGRESS maintenance
        EquipmentListing scope = saveDemoListing(
                owner, defaultCategory,
                "Demo Digital Storage Oscilloscope", "TekBench", "TBS-1052",
                "Clearly labelled sample dual-channel benchtop oscilloscope for electronics debugging.",
                "Demo Lab Bench 1", 3, Condition.GOOD, "250.00", "2000.00", "15000.00",
                "sample-digital-multimeter",
                Map.of("Bandwidth", "50 MHz", "Channels", "2", "Sample Flag", "Development Showcase")
        );
        inventoryService.initializeForListing(scope, 3, owner, "Demo oscilloscope initial stock");
        inventoryService.updateThreshold(scope.getId(), owner.getEmail(), new UpdateThresholdRequest(2, null));
        var asset1 = inventoryService.registerAsset(scope.getId(), owner.getEmail(),
                new RegisterAssetRequest("DEMO-SCOPE-01", "SN-DEMO-101", Condition.GOOD,
                        "Calibrated channel A/B", true, InventoryStatus.AVAILABLE, "Tag demo unit 1"));
        var asset2 = inventoryService.registerAsset(scope.getId(), owner.getEmail(),
                new RegisterAssetRequest("DEMO-SCOPE-02", "SN-DEMO-102", Condition.FAIR,
                        "Probe BNC connector loose", true, InventoryStatus.AVAILABLE, "Tag demo unit 2"));

        var activeMaint = maintenanceService.createMaintenanceRequest(owner.getEmail(),
                new CreateMaintenanceRequest(scope.getId(), asset2.id(), 1, InventoryStatus.AVAILABLE,
                        "Channel B BNC input loose during signal probe check", Condition.FAIR,
                        "Awaiting RF connector replacement", new BigDecimal("450.00")));
        maintenanceService.startMaintenance(activeMaint.id(), owner.getEmail(),
                new StartMaintenanceRequest(new BigDecimal("450.00"), "Disassembled front bezel", null));

        // 2. Low-stock sample equipment + completed maintenance record with INR spend
        EquipmentListing lidar = saveDemoListing(
                owner, defaultCategory,
                "Demo 360 LiDAR Scanner Kit", "RoboSense", "RS-16-Demo",
                "Clearly labelled sample laser distance scanner kit for SLAM mapping.",
                "Demo Arena Bay 2", 2, Condition.GOOD, "310.00", "2500.00", "19000.00",
                "sample-robotics-kit",
                Map.of("Range", "12 m", "Interface", "UART / USB", "Sample Flag", "Development Showcase")
        );
        inventoryService.initializeForListing(lidar, 2, owner, "Demo LiDAR initial stock");
        inventoryService.updateThreshold(lidar.getId(), owner.getEmail(), new UpdateThresholdRequest(2, null));
        var repaired = maintenanceService.createMaintenanceRequest(owner.getEmail(),
                new CreateMaintenanceRequest(lidar.getId(), null, 1, InventoryStatus.AVAILABLE,
                        "Optical window cleaning and belt tensioning", Condition.FAIR,
                        "Scheduled calibration", new BigDecimal("250.00")));
        maintenanceService.startMaintenance(repaired.id(), owner.getEmail(),
                new StartMaintenanceRequest(new BigDecimal("280.00"), "Replaced drive belt", null));
        maintenanceService.completeMaintenance(repaired.id(), owner.getEmail(),
                new CompleteMaintenanceRequest(new BigDecimal("320.00"),
                        "Verified RPM stability and distance accuracy", Condition.GOOD, null));

        // 3. Open maintenance ticket on microcontroller kit
        EquipmentListing esp = saveDemoListing(
                owner, defaultCategory,
                "Demo ESP32 Telemetry Node Pack", "Espressif", "ESP32-Demo",
                "Clearly labelled sample Wi-Fi/BLE microcontroller starter bundle.",
                "Demo Makerspace", 5, Condition.NEW, "40.00", "250.00", "700.00",
                "sample-esp32",
                Map.of("Voltage", "3.3V", "Connectivity", "Wi-Fi + BLE", "Sample Flag", "Development Showcase")
        );
        inventoryService.initializeForListing(esp, 5, owner, "Demo ESP32 initial stock");
        maintenanceService.createMaintenanceRequest(owner.getEmail(),
                new CreateMaintenanceRequest(esp.getId(), null, 1, InventoryStatus.AVAILABLE,
                        "Micro-USB power port intermittent on Node #3", Condition.FAIR,
                        "Queued for bench soldering", new BigDecimal("120.00")));

        log.info("Seeded isolated demo showcase data (student={}, owner={}, 3 sample listings, asset={}, {})",
                DEMO_STUDENT_EMAIL, DEMO_OWNER_EMAIL, asset1.assetCode(), asset2.assetCode());
    }

    private User ensureDemoAccount(String email, String fullName, Role role, String institution) {
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() -> {
            String rawSecret = (optionalDemoPassword != null && optionalDemoPassword.length() >= 8)
                    ? optionalDemoPassword
                    : generateRandomSecret();
            User user = new User();
            user.setFullName(fullName);
            user.setEmail(email);
            user.setPasswordHash(passwordEncoder.encode(rawSecret));
            user.setRole(role);
            user.setAccountStatus(AccountStatus.ACTIVE);
            user.setVerificationStatus(VerificationStatus.VERIFIED);
            user.setVerifiedAt(Instant.now());
            user.setInstitutionName(institution);
            return userRepository.save(user);
        });
    }

    private EquipmentListing saveDemoListing(
            User owner,
            EquipmentCategory category,
            String name,
            String brand,
            String model,
            String description,
            String location,
            int quantity,
            Condition condition,
            String dailyRate,
            String deposit,
            String replacementCost,
            String imageKey,
            Map<String, String> specs
    ) {
        EquipmentListing item = new EquipmentListing();
        item.owner = owner;
        item.category = category;
        item.name = name;
        item.brand = brand;
        item.model = model;
        item.description = description;
        item.location = location;
        item.quantity = quantity;
        item.condition = condition;
        item.dailyRate = new BigDecimal(dailyRate);
        item.deposit = new BigDecimal(deposit);
        item.replacementCost = new BigDecimal(replacementCost);
        item.imageKey = imageKey;
        item.status = Status.ACTIVE;
        item.sample = true;
        item.specifications.putAll(specs);
        return listings.saveAndFlush(item);
    }

    private static String generateRandomSecret() {
        byte[] bytes = new byte[36];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
