package com.protopool.equipment;

import com.protopool.engineering.dto.EngineeringDtos.CoaSpecUpsertRequest;
import com.protopool.engineering.service.CoaSpecService;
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
    private final CoaSpecService coaSpecService;
    private final String optionalDemoPassword;

    DemoEquipmentSeeder(
            UserRepository userRepository,
            Categories categories,
            Listings listings,
            PasswordEncoder passwordEncoder,
            InventoryService inventoryService,
            CoaSpecService coaSpecService,
            @Value("${PROTOPOOL_DEMO_PASSWORD:}") String optionalDemoPassword
    ) {
        this.userRepository = userRepository;
        this.categories = categories;
        this.listings = listings;
        this.passwordEncoder = passwordEncoder;
        this.inventoryService = inventoryService;
        this.coaSpecService = coaSpecService;
        this.optionalDemoPassword = optionalDemoPassword;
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
            if (spec.coaSpec() != null) {
                coaSpecService.seedCoaSpecIfAbsent(saved, spec.coaSpec());
            }
            inserted++;
        }

        if (inserted > 0) {
            log.info("Seeded {} demonstration equipment listings under {}", inserted, DEMO_CLUB_EMAIL);
        }
    }

    private User createDemoClubAccount() {
        String rawSecret;
        if (optionalDemoPassword != null && optionalDemoPassword.length() >= 8) {
            rawSecret = optionalDemoPassword;
        } else {
            byte[] randomSecret = new byte[36];
            new SecureRandom().nextBytes(randomSecret);
            rawSecret = Base64.getEncoder().encodeToString(randomSecret);
        }

        User club = new User();
        club.setFullName("ProtoPool Demo Robotics Club");
        club.setEmail(DEMO_CLUB_EMAIL);
        club.setPasswordHash(passwordEncoder.encode(rawSecret));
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
                        "sample-arduino-uno", Map.of("MCU", "ATmega328P", "Logic Voltage", "5V", "Interfaces", "UART, I2C, SPI"),
                        new CoaSpecUpsertRequest("ARDUINO_AVR", bd("5.00"), bd("7.00"), bd("12.00"), bd("5.00"),
                                50, 400, "UART,I2C,SPI,PWM,ANALOG,GPIO", 0, 14, "USB_5V", "NONE", null, null,
                                "HEADER_PINS", bd("950.00"), "Demo electronics distributor catalog", "ATmega328P 5V logic MCU")),
                new DemoSeedItem("Arduino Mega 2560 Rev3 Board", "Microcontrollers", "Arduino", "Mega 2560 Rev3",
                        "Extended-I/O ATmega2560 board with 54 digital pins, 16 analog inputs, and 4 hardware UARTs for robotic arms.",
                        "Central Innovation Lab", 4, Condition.NEW, "55.00", "450.00", "1650.00",
                        "sample-arduino-uno", Map.of("MCU", "ATmega2560", "Digital I/O", "54 Pins (15 PWM)", "Logic Voltage", "5V"),
                        new CoaSpecUpsertRequest("ARDUINO_AVR", bd("5.00"), bd("7.00"), bd("12.00"), bd("5.00"),
                                90, 500, "UART,I2C,SPI,PWM,ANALOG,GPIO", 0, 54, "USB_5V", "NONE", null, null,
                                "HEADER_PINS", bd("1650.00"), "Demo electronics distributor catalog", "High pin-count 5V controller for multi-axis robotics")),
                new DemoSeedItem("Raspberry Pi 4 Model B (4GB)", "Single Board Computers", "Raspberry Pi", "4B-4GB",
                        "Quad-core Linux single-board computer suitable for ROS2 vision and edge robotics.",
                        "Robotics Club Room 204", 3, Condition.NEW, "140.00", "1200.00", "5500.00",
                        "sample-raspberry-pi", Map.of("RAM", "4 GB LPDDR4", "GPIO", "40-Pin 3.3V", "Connectivity", "Wi-Fi, GbE, USB 3.0"),
                        new CoaSpecUpsertRequest("RASPBERRY_PI", bd("5.00"), bd("4.75"), bd("5.25"), bd("3.30"),
                                600, 1200, "I2C,SPI,UART,PWM,GPIO,USB,WIFI,BLE", 0, 26, "USB_C", "NONE", null, null,
                                "HEADER_PINS", bd("5800.00"), "Demo Raspberry Pi retail reference", "3.3V GPIO only; no native analog ADC")),
                new DemoSeedItem("ESP32-WROOM-32 DevKit", "IoT Modules", "Espressif", "DevKitC V4",
                        "Dual-core Wi-Fi and Bluetooth LE development board for wireless telemetry nodes.",
                        "ECE Makerspace", 8, Condition.NEW, "30.00", "200.00", "550.00",
                        "sample-esp32", Map.of("Logic Voltage", "3.3V", "Wireless", "Wi-Fi 802.11n + BLE 4.2", "Interfaces", "I2C, SPI, ADC, PWM"),
                        new CoaSpecUpsertRequest("ESP32", bd("3.30"), bd("4.50"), bd("5.50"), bd("3.30"),
                                160, 500, "I2C,SPI,UART,PWM,ANALOG,GPIO,WIFI,BLE", 0, 24, "USB_5V", "NONE", null, null,
                                "HEADER_PINS", bd("590.00"), "Demo maker store reference", "3.3V logic pins; Wi-Fi current peaks ~240mA")),
                new DemoSeedItem("ESP8266 NodeMCU Wi-Fi Board", "IoT Modules", "Espressif", "NodeMCU V3",
                        "Compact 3.3V Wi-Fi SoC module with integrated USB-UART bridge for MQTT and smart greenhouse telemetry.",
                        "ECE Makerspace", 9, Condition.GOOD, "22.00", "150.00", "380.00",
                        "sample-esp32", Map.of("Logic Voltage", "3.3V", "Wireless", "802.11 b/g/n Wi-Fi", "GPIO", "11 Digital + 1 ADC"),
                        new CoaSpecUpsertRequest("ESP8266", bd("3.30"), bd("4.50"), bd("5.50"), bd("3.30"),
                                80, 350, "I2C,SPI,UART,PWM,ANALOG,GPIO,WIFI", 0, 11, "USB_5V", "NONE", null, null,
                                "HEADER_PINS", bd("380.00"), "Demo maker store reference", "3.3V Wi-Fi IoT node with onboard LDO")),
                new DemoSeedItem("HC-SR04 Ultrasonic Sensor Pack", "Sensors", "Generic", "HC-SR04",
                        "Non-contact ultrasonic distance module (2 cm to 400 cm) for obstacle avoidance bots.",
                        "Central Innovation Lab", 10, Condition.GOOD, "15.00", "100.00", "220.00",
                        "sample-ultrasonic-sensor", Map.of("Operating Voltage", "5V DC", "Range", "2 cm - 400 cm", "Beam Angle", "15 deg"),
                        new CoaSpecUpsertRequest("PERIPHERAL", bd("5.00"), bd("4.50"), bd("5.50"), bd("5.00"),
                                15, null, "GPIO,PWM", 2, 0, "BUS_POWERED", "NONE", null, null,
                                "HEADER_PINS", bd("220.00"), "Demo sensor pack reference", "5V TRIG/ECHO ultrasonic rangefinder")),
                new DemoSeedItem("IR Obstacle & Line Follower Sensor Array", "Sensors", "RobotParts", "FC-51 IR Sensor",
                        "Infrared reflective proximity and line-tracking sensor module with LM393 comparator and sensitivity trimpot.",
                        "Central Innovation Lab", 14, Condition.NEW, "12.00", "80.00", "180.00",
                        "sample-ultrasonic-sensor", Map.of("Detection Range", "2 cm - 30 cm", "Output", "Active-Low Digital", "Supply", "3.3V - 5V"),
                        new CoaSpecUpsertRequest("PERIPHERAL", bd("5.00"), bd("3.30"), bd("5.50"), bd("5.00"),
                                20, null, "GPIO", 1, 0, "BUS_POWERED", "NONE", null, null,
                                "HEADER_PINS", bd("180.00"), "Demo sensor reference", "Digital IR proximity detector for line followers")),
                new DemoSeedItem("DHT22 Temperature and Humidity Sensor", "Sensors", "Aosong", "AM2302 / DHT22",
                        "Calibrated digital ambient temperature and relative humidity probe for IoT monitoring and lab climate logs.",
                        "ECE Makerspace", 8, Condition.NEW, "18.00", "120.00", "320.00",
                        "sample-ultrasonic-sensor", Map.of("Temp Range", "-40 to 80 C", "Humidity Range", "0 - 100% RH", "Interface", "Single-Bus Digital"),
                        new CoaSpecUpsertRequest("PERIPHERAL", bd("3.30"), bd("3.30"), bd("5.50"), bd("3.30"),
                                2, null, "GPIO", 1, 0, "BUS_POWERED", "NONE", null, null,
                                "HEADER_PINS", bd("320.00"), "Demo environmental sensor reference", "3.3V/5V compatible digital environmental sensor")),
                new DemoSeedItem("MG996R High-Torque Servo Motor", "Motors and Motor Drivers", "TowerPro", "MG996R",
                        "Metal-gear PWM servo motor suited for robotic arms, pan-tilt mounts, and grippers.",
                        "Mechatronics Bay", 5, Condition.GOOD, "40.00", "300.00", "750.00",
                        "sample-servo-motor", Map.of("Supply Voltage", "4.8V - 7.2V", "Stall Torque", "11 kg-cm @ 6V", "Control", "50 Hz PWM"),
                        new CoaSpecUpsertRequest("ACTUATOR", bd("6.00"), bd("4.80"), bd("7.20"), bd("5.00"),
                                900, null, "PWM,GPIO", 1, 0, "DC_6V", "SERVO", null, null,
                                "HEADER_PINS", bd("750.00"), "Demo actuator reference", "High stall current (~1.2A); use external servo rail")),
                new DemoSeedItem("12V High-Torque Geared DC Motor Set", "Motors and Motor Drivers", "JohnsonTech", "DC-12V-300RPM",
                        "Matched pair of 12V 300 RPM metal-gear DC traction motors with mounting brackets for mobile rovers.",
                        "Mechatronics Bay", 6, Condition.GOOD, "35.00", "250.00", "680.00",
                        "sample-servo-motor", Map.of("Rated Voltage", "12V DC", "No-Load Speed", "300 RPM", "Torque", "3.5 kg-cm"),
                        new CoaSpecUpsertRequest("ACTUATOR", bd("12.00"), bd("6.00"), bd("12.00"), bd("5.00"),
                                800, null, "PWM,GPIO", 2, 0, "LIPO_2S_3S", "DC", null, null,
                                "TERMINAL_BLOCK", bd("680.00"), "Demo actuator catalog reference", "Requires dual H-bridge driver such as L298N")),
                new DemoSeedItem("L298N Dual H-Bridge Motor Driver Module", "Motors and Motor Drivers", "STMicro", "L298N Motor Driver",
                        "Dual-channel H-bridge motor driver breakout supporting bidirectional speed control for 2 DC or 1 stepper motor.",
                        "Mechatronics Bay", 7, Condition.NEW, "25.00", "180.00", "420.00",
                        "sample-servo-motor", Map.of("Driver IC", "L298N Dual H-Bridge", "Drive Voltage", "5V - 35V DC", "Peak Current", "2A per Channel"),
                        new CoaSpecUpsertRequest("DRIVER", bd("5.00"), bd("5.00"), bd("35.00"), bd("5.00"),
                                40, null, "PWM,GPIO", 4, 0, "LIPO_2S_3S", "DC", bd("35.00"), bd("2.00"),
                                "TERMINAL_BLOCK", bd("420.00"), "Demo motor driver reference", "2A/channel H-bridge driver with onboard 5V regulator")),
                new DemoSeedItem("NEMA 17 Bipolar Stepper Motor + A4988 Kit", "Motors and Motor Drivers", "StepperOnline", "17HS4401",
                        "1.8-degree NEMA 17 precision stepper motor paired with A4988 microstepping carrier for CNC and robotic joints.",
                        "Mechatronics Bay", 4, Condition.GOOD, "60.00", "450.00", "1350.00",
                        "sample-servo-motor", Map.of("Step Angle", "1.8 deg (200 steps/rev)", "Holding Torque", "40 N-cm", "Driver", "A4988 Included"),
                        new CoaSpecUpsertRequest("ACTUATOR", bd("12.00"), bd("8.00"), bd("24.00"), bd("5.00"),
                                1500, null, "GPIO,PWM", 2, 0, "DC_PSU", "STEPPER", null, null,
                                "HEADER_PINS", bd("1350.00"), "Demo motion actuator reference", "Requires STEP/DIR pulses and 8-24V motor supply")),
                new DemoSeedItem("830-Point Solderless Breadboard Set", "Prototyping Tools", "MB-102", "830-PT",
                        "Dual power-rail breadboard for rapid circuit assembly and modular sensor testing.",
                        "ECE Makerspace", 12, Condition.NEW, "20.00", "100.00", "280.00",
                        "sample-breadboard", Map.of("Tie Points", "830", "Power Rails", "Dual 3.3V/5V Ready", "Pitch", "2.54 mm"),
                        null),
                new DemoSeedItem("120-Piece Dupont Jumper Wire Kit", "Prototyping Tools", "ProtoBench", "JW-120-MF",
                        "Color-coded 20 cm Male-Male, Male-Female, and Female-Female ribbon jumper wires for microcontroller rigs.",
                        "ECE Makerspace", 15, Condition.NEW, "10.00", "60.00", "160.00",
                        "sample-breadboard", Map.of("Count", "120 Wires (40 each)", "Length", "20 cm", "Pitch", "2.54 mm Dupont"),
                        null),
                new DemoSeedItem("True-RMS Digital Multimeter", "Laboratory Equipment", "UNI-T", "UT61E+",
                        "Bench-grade handheld multimeter for continuity, voltage, current, and resistance diagnostics.",
                        "Instrumentation Bench", 4, Condition.GOOD, "95.00", "800.00", "3800.00",
                        "sample-digital-multimeter", Map.of("Measurement", "True RMS AC/DC", "Safety Rating", "CAT III 1000V", "Continuity", "Audible Buzzer"),
                        new CoaSpecUpsertRequest("INSTRUMENT", bd("9.00"), null, null, null,
                                null, null, "USB", 0, 0, "BATTERY", "NONE", null, null,
                                "BANANA_JACK", bd("3900.00"), "Demo test instrument reference", "Bench diagnostics instrument")),
                new DemoSeedItem("100 MHz Dual-Channel Digital Oscilloscope", "Laboratory Equipment", "RigolBench", "DS1102Z-Demo",
                        "Benchtop dual-channel digital storage oscilloscope (100 MHz, 1 GSa/s) with 10x probes for PWM and SPI signal debug.",
                        "Instrumentation Bench", 2, Condition.GOOD, "260.00", "2200.00", "24000.00",
                        "sample-digital-multimeter", Map.of("Bandwidth", "100 MHz", "Channels", "2 Analog", "Sample Rate", "1 GSa/s"),
                        new CoaSpecUpsertRequest("INSTRUMENT", bd("230.00"), null, null, null,
                                null, null, "USB", 0, 0, "AC_MAINS", "NONE", null, null,
                                "BNC", bd("24000.00"), "Demo laboratory instrumentation reference", "Benchtop waveform diagnostics oscilloscope")),
                new DemoSeedItem("Ender-3 V2 FDM 3D Printer", "3D Printers", "Creality", "Ender-3 V2",
                        "Quiet 220x220x250 mm filament 3D printer for custom brackets, mounts, and enclosures.",
                        "Rapid Prototyping Annex", 2, Condition.GOOD, "320.00", "3000.00", "18500.00",
                        "sample-3d-printer", Map.of("Build Volume", "220 x 220 x 250 mm", "Nozzle", "0.4 mm Brass", "Materials", "PLA, PETG, TPU"),
                        null),
                new DemoSeedItem("4WD Autonomous Rover Chassis Kit", "Robotics Kits", "ProtoPool Lab", "Robotics Starter Kit 4WD",
                        "Complete Robotics Starter Kit: 4WD chassis with DC geared motors, optical encoders, caster deck, and battery holder.",
                        "Robotics Club Room 204", 3, Condition.FAIR, "180.00", "1500.00", "4200.00",
                        "sample-robotics-kit", Map.of("Drive", "4WD DC Geared", "Encoders", "Optical Quadrature", "Deck", "Dual-layer Acrylic"),
                        new CoaSpecUpsertRequest("ACTUATOR", bd("6.00"), bd("5.00"), bd("9.00"), bd("5.00"),
                                1200, null, "PWM,GPIO", 4, 0, "LIPO_2S_3S", "DC", null, null,
                                "TERMINAL_BLOCK", bd("4200.00"), "Demo chassis kit reference", "Requires dual H-bridge motor driver")),
                new DemoSeedItem("Battery and Power Supply Kit (0-30V PSU & 3S LiPo)", "Power Supply and Batteries", "Korad / Orange", "30V-5A PSU + 3S LiPo",
                        "Regulated 0-30V 5A bench DC power supply bundled with 11.1V 2200mAh 3S LiPo battery and XT60 protection harness.",
                        "Instrumentation Bench", 4, Condition.GOOD, "85.00", "700.00", "4600.00",
                        "sample-digital-multimeter", Map.of("Bench Output", "0-30V / 0-5A CC/CV", "Battery Pack", "11.1V 3S 2200mAh LiPo", "Connector", "Banana / XT60"),
                        new CoaSpecUpsertRequest("POWER_SUPPLY", bd("12.00"), bd("5.00"), bd("30.00"), null,
                                null, 5000, "USB", 0, 0, "AC_MAINS", "NONE", null, null,
                                "TERMINAL_BLOCK", bd("4600.00"), "Demo power supply & battery reference", "High-current 5A rail safely powers motors & SBCs")),
                new DemoSeedItem("Temperature-Controlled Digital Soldering Station (60W)", "Prototyping Tools", "HakkoBench", "FX-888D Demo",
                        "60W ESD-safe digital soldering station (200-480 C) with brass tip cleaner, solder spool, and desoldering pump.",
                        "Rapid Prototyping Annex", 3, Condition.GOOD, "75.00", "650.00", "4500.00",
                        "sample-breadboard", Map.of("Power", "60W Ceramic Heater", "Temp Range", "200 C - 480 C", "Safety", "ESD-Safe Grounded"),
                        new CoaSpecUpsertRequest("INSTRUMENT", bd("230.00"), null, null, null,
                                null, null, "USB", 0, 0, "AC_MAINS", "NONE", null, null,
                                "TERMINAL_BLOCK", bd("4500.00"), "Demo fabrication bench tool reference", "Bench soldering and PCB rework station")),
                new DemoSeedItem("NRF24L01 & LoRa SX1278 Wireless Communication Kit", "Communication Modules", "Ai-Thinker", "SX1278 + NRF24L01",
                        "Long-range 433 MHz LoRa transceiver + 2.4 GHz NRF24L01+ PA/LNA wireless communication pair for telemetry links.",
                        "ECE Makerspace", 6, Condition.NEW, "35.00", "280.00", "920.00",
                        "sample-esp32", Map.of("Bands", "433 MHz LoRa + 2.4 GHz", "Interface", "SPI 3.3V", "Range", "Up to 3 km LoS"),
                        new CoaSpecUpsertRequest("PERIPHERAL", bd("3.30"), bd("3.00"), bd("3.60"), bd("3.30"),
                                120, null, "SPI,GPIO", 4, 0, "BUS_POWERED", "NONE", null, null,
                                "HEADER_PINS", bd("920.00"), "Demo RF communication kit reference", "3.3V SPI radio module; do not connect 5V VCC"))
        );
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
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
            Map<String, String> specifications,
            CoaSpecUpsertRequest coaSpec
    ) {
    }
}
