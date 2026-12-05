package com.protopool.equipment;

import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingItem;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistStatus;
import com.protopool.booking.repository.BookingItemRepository;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.WaitlistQueueRepository;
import com.protopool.engineering.dto.EngineeringDtos.CoaSpecUpsertRequest;
import com.protopool.engineering.dto.EngineeringDtos.ProjectPlanItemInput;
import com.protopool.engineering.dto.EngineeringDtos.SaveProjectPlanRequest;
import com.protopool.engineering.model.CompatibilityStatus;
import com.protopool.engineering.model.OptimizerMode;
import com.protopool.engineering.repository.ProjectPlanRepository;
import com.protopool.engineering.service.CoaSpecService;
import com.protopool.engineering.service.ProjectBuilderService;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Optional isolated showcase seeder for end-to-end demonstrations of
 * inventory, serialized assets, low-stock alerts, maintenance lifecycles,
 * booking/waitlist analytics history, COA specs, and saved student project plans.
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
    private final CoaSpecService coaSpecService;
    private final BookingRepository bookingRepository;
    private final BookingItemRepository bookingItemRepository;
    private final WaitlistQueueRepository waitlistQueueRepository;
    private final ProjectBuilderService projectBuilderService;
    private final ProjectPlanRepository projectPlanRepository;
    private final String optionalDemoPassword;

    DemoWorkspaceSeeder(
            UserRepository userRepository,
            Categories categories,
            Listings listings,
            PasswordEncoder passwordEncoder,
            InventoryService inventoryService,
            MaintenanceService maintenanceService,
            CoaSpecService coaSpecService,
            BookingRepository bookingRepository,
            BookingItemRepository bookingItemRepository,
            WaitlistQueueRepository waitlistQueueRepository,
            ProjectBuilderService projectBuilderService,
            ProjectPlanRepository projectPlanRepository,
            @Value("${PROTOPOOL_DEMO_PASSWORD:}") String optionalDemoPassword
    ) {
        this.userRepository = userRepository;
        this.categories = categories;
        this.listings = listings;
        this.passwordEncoder = passwordEncoder;
        this.inventoryService = inventoryService;
        this.maintenanceService = maintenanceService;
        this.coaSpecService = coaSpecService;
        this.bookingRepository = bookingRepository;
        this.bookingItemRepository = bookingItemRepository;
        this.waitlistQueueRepository = waitlistQueueRepository;
        this.projectBuilderService = projectBuilderService;
        this.projectPlanRepository = projectPlanRepository;
        this.optionalDemoPassword = optionalDemoPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        User student = ensureDemoAccount(DEMO_STUDENT_EMAIL, "Demo Engineering Student", Role.STUDENT, "ProtoPool Demo College");
        User owner = ensureDemoAccount(DEMO_OWNER_EMAIL, "Demo Robotics Owner", Role.OWNER, "Demo Instrumentation Lab");

        if (!listings.findByOwnerIdOrderByIdDesc(owner.getId()).isEmpty()) {
            return;
        }

        Map<String, EquipmentCategory> categoryByName = categories.findAllByOrderByNameAsc().stream()
                .collect(java.util.stream.Collectors.toMap(
                        EquipmentCategory::getName,
                        c -> c,
                        (first, second) -> first
                ));
        EquipmentCategory fallbackCategory = categoryByName.values().stream().findFirst().orElse(null);
        if (fallbackCategory == null) {
            return;
        }
        EquipmentCategory labCategory = categoryByName.getOrDefault("Laboratory Equipment", fallbackCategory);
        EquipmentCategory sensorCategory = categoryByName.getOrDefault("Sensors", fallbackCategory);
        EquipmentCategory iotCategory = categoryByName.getOrDefault("IoT Modules", fallbackCategory);

        // 1. Sample equipment with serialized assets, low-stock threshold, and IN_PROGRESS maintenance
        EquipmentListing scope = saveDemoListing(
                owner, labCategory,
                "Demo Digital Storage Oscilloscope", "TekBench", "TBS-1052",
                "Clearly labelled sample dual-channel benchtop oscilloscope for electronics debugging.",
                "Demo Lab Bench 1", 3, Condition.GOOD, "250.00", "2000.00", "15000.00",
                "sample-digital-multimeter",
                Map.of("Bandwidth", "50 MHz", "Channels", "2", "Sample Flag", "Development Showcase")
        );
        inventoryService.initializeForListing(scope, 3, owner, "Demo oscilloscope initial stock");
        inventoryService.updateThreshold(scope.getId(), owner.getEmail(), new UpdateThresholdRequest(2, null));
        coaSpecService.seedCoaSpecIfAbsent(scope, new CoaSpecUpsertRequest(
                "INSTRUMENT", new BigDecimal("230.00"), null, null, null, null, null,
                "USB", 0, 0, "AC_MAINS", "NONE", null, null, "BNC",
                new BigDecimal("18500.00"), "Demo lab equipment reference", "50 MHz dual-channel oscilloscope"
        ));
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
                owner, sensorCategory,
                "Demo 360 LiDAR Scanner Kit", "RoboSense", "RS-16-Demo",
                "Clearly labelled sample laser distance scanner kit for SLAM mapping.",
                "Demo Arena Bay 2", 2, Condition.GOOD, "310.00", "2500.00", "19000.00",
                "sample-robotics-kit",
                Map.of("Range", "12 m", "Interface", "UART / USB", "Sample Flag", "Development Showcase")
        );
        inventoryService.initializeForListing(lidar, 2, owner, "Demo LiDAR initial stock");
        inventoryService.updateThreshold(lidar.getId(), owner.getEmail(), new UpdateThresholdRequest(2, null));
        coaSpecService.seedCoaSpecIfAbsent(lidar, new CoaSpecUpsertRequest(
                "PERIPHERAL", new BigDecimal("5.00"), new BigDecimal("4.75"), new BigDecimal("5.25"),
                new BigDecimal("3.30"), 450, null, "UART,USB", 2, 0, "USB_5V", "NONE", null, null,
                "JST_XH", new BigDecimal("19500.00"), "Demo LiDAR catalog reference", "3.3V UART laser range scanner"
        ));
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
                owner, iotCategory,
                "Demo ESP32 Telemetry Node Pack", "Espressif", "ESP32-Demo",
                "Clearly labelled sample Wi-Fi/BLE microcontroller starter bundle.",
                "Demo Makerspace", 5, Condition.NEW, "40.00", "250.00", "700.00",
                "sample-esp32",
                Map.of("Voltage", "3.3V", "Connectivity", "Wi-Fi + BLE", "Sample Flag", "Development Showcase")
        );
        inventoryService.initializeForListing(esp, 5, owner, "Demo ESP32 initial stock");
        coaSpecService.seedCoaSpecIfAbsent(esp, new CoaSpecUpsertRequest(
                "ESP32", new BigDecimal("3.30"), new BigDecimal("4.50"), new BigDecimal("5.50"),
                new BigDecimal("3.30"), 160, 500, "I2C,SPI,UART,PWM,ANALOG,GPIO,WIFI,BLE", 0, 24,
                "USB_5V", "NONE", null, null, "HEADER_PINS",
                new BigDecimal("650.00"), "Demo maker electronics reference", "3.3V dual-core Wi-Fi/BLE node"
        ));
        maintenanceService.createMaintenanceRequest(owner.getEmail(),
                new CreateMaintenanceRequest(esp.getId(), null, 1, InventoryStatus.AVAILABLE,
                        "Micro-USB power port intermittent on Node #3", Condition.FAIR,
                        "Queued for bench soldering", new BigDecimal("120.00")));

        // 4. Multi-week historical rental bookings & waitlist for Phase 5-7 demonstrations
        if (bookingRepository.findAllByOwnerIdOrderByRequestedAtDescIdDesc(owner.getId()).isEmpty()) {
            LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
            seedBooking(owner, student, scope, today.minusWeeks(4), 3, BookingStatus.RETURNED, "PP-DEMO-01");
            seedBooking(owner, student, lidar, today.minusWeeks(3), 4, BookingStatus.RETURNED, "PP-DEMO-02");
            seedBooking(owner, student, esp, today.minusWeeks(2), 5, BookingStatus.RETURNED, "PP-DEMO-03");
            seedBooking(owner, student, esp, today.minusWeeks(1), 6, BookingStatus.RETURNED, "PP-DEMO-04");
            seedBooking(owner, student, scope, today, 2, BookingStatus.CONFIRMED, "PP-DEMO-LIVE");

            WaitlistEntry wl = new WaitlistEntry();
            wl.setStudent(student);
            wl.setEquipment(lidar);
            wl.setStartDate(today.plusDays(1));
            wl.setEndDate(today.plusDays(4));
            wl.setRequestedQuantity(1);
            wl.setStatus(WaitlistStatus.WAITING);
            waitlistQueueRepository.save(wl);
        }

        // 5. Saved demo Student Smart Project Plan
        if (projectPlanRepository.findByStudentIdOrderByUpdatedAtDesc(student.getId()).isEmpty()) {
            projectBuilderService.savePlan(new SaveProjectPlanRequest(
                    "Demo Autonomous Telemetry Rover",
                    "IOT_GREENHOUSE",
                    "IoT & Environmental Sensing",
                    "Opt-in showcase build combining ESP32 controller, LiDAR ranging, and bench oscilloscope verification.",
                    new BigDecimal("2500.00"),
                    5,
                    null,
                    null,
                    OptimizerMode.DP_KNAPSACK,
                    CompatibilityStatus.COMPATIBLE,
                    List.of(
                            new ProjectPlanItemInput("WiFi Microcontroller", esp.getId(), null, 1, true, null, "Primary MCU"),
                            new ProjectPlanItemInput("Vision / Ranging Sensor", lidar.getId(), null, 1, true, null, "UART SLAM scanner")
                    )
            ), student.getEmail());
        }

        log.info("Seeded isolated demo showcase data (student={}, owner={}, 3 sample listings, asset={}, {}, 5 analytics bookings, 1 project plan)",
                DEMO_STUDENT_EMAIL, DEMO_OWNER_EMAIL, asset1.assetCode(), asset2.assetCode());
    }

    private void seedBooking(
            User owner,
            User student,
            EquipmentListing eq,
            LocalDate startDate,
            int rentalDays,
            BookingStatus status,
            String ref
    ) {
        Booking b = new Booking();
        b.setBookingReference(ref);
        b.setStudent(student);
        b.setOwner(owner);
        b.setEquipment(eq);
        b.setRequestedQuantity(1);
        b.setStartDate(startDate);
        b.setEndDate(startDate.plusDays(rentalDays));
        b.setRentalDays(rentalDays);
        b.setStatus(status);
        BigDecimal rate = eq.getDailyRate();
        BigDecimal subtotal = rate.multiply(BigDecimal.valueOf(rentalDays));
        BigDecimal dep = eq.getDeposit() != null ? eq.getDeposit() : BigDecimal.ZERO;
        b.setDailyRateSnapshot(rate);
        b.setRentalSubtotal(subtotal);
        b.setRefundableDepositSnapshot(dep);
        b.setTotalEstimatedAmount(subtotal.add(dep));
        b.setPurposeNotes("Opt-in showcase demonstration booking");
        Instant now = Instant.now();
        b.setApprovedAt(now);
        if (status == BookingStatus.RETURNED) {
            b.setIssuedAt(now);
            b.setReturnedAt(now);
        }
        Booking saved = bookingRepository.saveAndFlush(b);
        BookingItem item = new BookingItem();
        item.setBooking(saved);
        item.setEquipment(eq);
        item.setQuantity(1);
        item.setDailyRateSnapshot(rate);
        item.setDepositSnapshot(dep);
        item.setLineSubtotal(subtotal);
        bookingItemRepository.save(item);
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
