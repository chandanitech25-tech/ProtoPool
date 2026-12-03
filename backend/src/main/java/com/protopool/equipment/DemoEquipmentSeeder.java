package com.protopool.equipment;

import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentListing.Status;
import com.protopool.inventory.service.InventoryService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Optional development seeder for clearly labelled demonstration equipment.
 * Disabled by default; activates only when {@code protopool.seed.demo-equipment=true}.
 * Uses a dedicated non-personal demo club custodian so real user records are never touched.
 */
@Component
@ConditionalOnProperty(name = "protopool.seed.demo-equipment", havingValue = "true")
public class DemoEquipmentSeeder implements ApplicationRunner {

    static final String DEMO_CLUB_EMAIL = "demo-robotics-club@protopool.local";
    private static final Logger log = LoggerFactory.getLogger(DemoEquipmentSeeder.class);

    private final UserRepository userRepository;
    private final Categories categories;
    private final Listings listings;
    private final PasswordEncoder passwordEncoder;
    private final InventoryService inventoryService;

    DemoEquipmentSeeder(
            UserRepository userRepository,
            Categories categories,
            Listings listings,
            PasswordEncoder passwordEncoder,
            InventoryService inventoryService
    ) {
        this.userRepository = userRepository;
        this.categories = categories;
        this.listings = listings;
        this.passwordEncoder = passwordEncoder;
        this.inventoryService = inventoryService;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        User demoClub = userRepository.findByEmailIgnoreCase(DEMO_CLUB_EMAIL)
                .orElseGet(this::createDemoClubAccount);

        Map<String, EquipmentCategory> categoryByName = categories.findAllByOrderByNameAsc()
                .stream()
                .collect(Collectors.toMap(EquipmentCategory::getName, c -> c));

        Set<String> existingNames = listings.findByOwnerIdOrderByIdDesc(demoClub.getId())
                .stream()
                .map(listing -> listing.name)
                .collect(Collectors.toSet());

        int inserted = 0;
        for (DemoSeedItem spec : demoCatalog()) {
            if (existingNames.contains(spec.name())) {
                continue;
            }
            EquipmentCategory category = categoryByName.get(spec.categoryName());
            if (category == null) {
                continue;
            }
            EquipmentListing item = new EquipmentListing();
            item.owner = demoClub;
            item.category = category;
            item.name = spec.name();
            item.brand = spec.brand();
            item.model = spec.model();
            item.description = spec.description();
            item.location = spec.location();
            item.quantity = spec.quantity();
            item.condition = spec.condition();
            item.dailyRate = new BigDecimal(spec.dailyRate());
            item.deposit = new BigDecimal(spec.deposit());
            item.replacementCost = new BigDecimal(spec.replacementCost());
            item.imageKey = spec.imageKey();
            item.status = Status.ACTIVE;
            item.sample = true;
            item.specifications.putAll(spec.specifications());
            EquipmentListing saved = listings.saveAndFlush(item);
            inventoryService.initializeForListing(saved, saved.getQuantity(), demoClub,
                    "Demo equipment catalog initialization");
            inserted++;
        }

        if (inserted > 0) {
            log.info("Seeded {} demonstration equipment listings under {}", inserted, DEMO_CLUB_EMAIL);
        }
    }

    private User createDemoClubAccount() {
        byte[] randomSecret = new byte[36];
        new SecureRandom().nextBytes(randomSecret);

        User club = new User();
        club.setFullName("ProtoPool Demo Robotics Club");
        club.setEmail(DEMO_CLUB_EMAIL);
        club.setPasswordHash(passwordEncoder.encode(Base64.getEncoder().encodeToString(randomSecret)));
        club.setRole(Role.CLUB_ADMIN);
        club.setAccountStatus(AccountStatus.ACTIVE);
        club.setVerificationStatus(VerificationStatus.VERIFIED);
        club.setVerifiedAt(Instant.now());
        club.setInstitutionName("ProtoPool Campus Showcase Lab");
        return userRepository.save(club);
    }

    private List<DemoSeedItem> demoCatalog() {
        return List.of(
                new DemoSeedItem("Arduino UNO R3 Starter Board", "Microcontrollers", "Arduino", "UNO R3",
                        "Classic ATmega328P microcontroller board with USB-B cable for rapid sensor prototyping.",
                        "Central Innovation Lab", 6, Condition.GOOD, "35.00", "250.00", "900.00",
                        "sample-arduino-uno", Map.of("MCU", "ATmega328P", "Logic Voltage", "5V", "Interfaces", "UART, I2C, SPI")),
                new DemoSeedItem("Raspberry Pi 4 Model B (4GB)", "Single Board Computers", "Raspberry Pi", "4B-4GB",
                        "Quad-core Linux single-board computer suitable for ROS2 vision and edge robotics.",
                        "Robotics Club Room 204", 3, Condition.NEW, "140.00", "1200.00", "5500.00",
                        "sample-raspberry-pi", Map.of("RAM", "4 GB LPDDR4", "GPIO", "40-Pin 3.3V", "Connectivity", "Wi-Fi, GbE, USB 3.0")),
                new DemoSeedItem("ESP32-WROOM-32 DevKit", "IoT Modules", "Espressif", "DevKitC V4",
                        "Dual-core Wi-Fi and Bluetooth LE development board for wireless telemetry nodes.",
                        "ECE Makerspace", 8, Condition.NEW, "30.00", "200.00", "550.00",
                        "sample-esp32", Map.of("Logic Voltage", "3.3V", "Wireless", "Wi-Fi 802.11n + BLE 4.2", "Interfaces", "I2C, SPI, ADC, PWM")),
                new DemoSeedItem("HC-SR04 Ultrasonic Sensor Pack", "Sensors", "Generic", "HC-SR04",
                        "Non-contact ultrasonic distance module (2 cm to 400 cm) for obstacle avoidance bots.",
                        "Central Innovation Lab", 10, Condition.GOOD, "15.00", "100.00", "220.00",
                        "sample-ultrasonic-sensor", Map.of("Operating Voltage", "5V DC", "Range", "2 cm - 400 cm", "Beam Angle", "15 deg")),
                new DemoSeedItem("MG996R High-Torque Servo Motor", "Motors and Motor Drivers", "TowerPro", "MG996R",
                        "Metal-gear PWM servo motor suited for robotic arms, pan-tilt mounts, and grippers.",
                        "Mechatronics Bay", 5, Condition.GOOD, "40.00", "300.00", "750.00",
                        "sample-servo-motor", Map.of("Supply Voltage", "4.8V - 7.2V", "Stall Torque", "11 kg-cm @ 6V", "Control", "50 Hz PWM")),
                new DemoSeedItem("4WD Autonomous Rover Chassis Kit", "Robotics Kits", "ProtoPool Lab", "Rover-4WD",
                        "Complete four-wheel drive chassis with DC geared motors, encoders, and acrylic deck.",
                        "Robotics Club Room 204", 2, Condition.FAIR, "180.00", "1500.00", "4200.00",
                        "sample-robotics-kit", Map.of("Drive", "4WD DC Geared", "Encoders", "Optical Quadrature", "Deck", "Dual-layer Acrylic")),
                new DemoSeedItem("830-Point Solderless Breadboard Set", "Prototyping Tools", "MB-102", "830-PT",
                        "Dual power-rail breadboard bundled with male-to-male and female-to-male jumper wires.",
                        "ECE Makerspace", 12, Condition.NEW, "20.00", "100.00", "280.00",
                        "sample-breadboard", Map.of("Tie Points", "830", "Power Rails", "Dual 3.3V/5V Ready", "Pitch", "2.54 mm")),
                new DemoSeedItem("True-RMS Digital Multimeter", "Laboratory Equipment", "UNI-T", "UT61E+",
                        "Bench-grade handheld multimeter for continuity, voltage, current, and resistance diagnostics.",
                        "Instrumentation Bench", 4, Condition.GOOD, "95.00", "800.00", "3800.00",
                        "sample-digital-multimeter", Map.of("Measurement", "True RMS AC/DC", "Safety Rating", "CAT III 1000V", "Continuity", "Audible Buzzer")),
                new DemoSeedItem("Ender-3 V2 FDM 3D Printer", "3D Printers", "Creality", "Ender-3 V2",
                        "Quiet 220x220x250 mm filament 3D printer for custom brackets, mounts, and enclosures.",
                        "Rapid Prototyping Annex", 2, Condition.GOOD, "320.00", "3000.00", "18500.00",
                        "sample-3d-printer", Map.of("Build Volume", "220 x 220 x 250 mm", "Nozzle", "0.4 mm Brass", "Materials", "PLA, PETG, TPU"))
        );
    }

    private record DemoSeedItem(
            String name,
            String categoryName,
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
            Map<String, String> specifications
    ) {
    }
}
