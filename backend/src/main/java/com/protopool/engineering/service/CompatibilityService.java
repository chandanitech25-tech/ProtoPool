package com.protopool.engineering.service;

import com.protopool.engineering.dto.EngineeringDtos.AdHocComponentSpec;
import com.protopool.engineering.dto.EngineeringDtos.CoaSpecView;
import com.protopool.engineering.dto.EngineeringDtos.CompatibilityCheckRequest;
import com.protopool.engineering.dto.EngineeringDtos.CompatibilityCheckResponse;
import com.protopool.engineering.dto.EngineeringDtos.CompatibilityRuleFinding;
import com.protopool.engineering.dto.EngineeringDtos.ComponentSpecAudit;
import com.protopool.engineering.model.CompatibilityStatus;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Deterministic rule-based Hardware & Computer Organization & Architecture (COA) compatibility checker.
 * Evaluates operating voltages, logic levels, bus interfaces (I2C/SPI/UART/PWM/ANALOG), GPIO budgets,
 * current budgets, motor-driver ratings, and connector compatibility.
 * Never fabricates missing specs: missing fields surface explicitly as {@code INSUFFICIENT_INFO}.
 */
@Service
@Transactional(readOnly = true)
public class CompatibilityService {

    private static final String DISCLAIMER =
            "Educational COA static compatibility check based solely on declared hardware specifications. "
                    + "Not a certified electrical safety guarantee; always verify datasheets, decoupling, and wiring polarity before energizing hardware.";

    private final EquipmentService equipmentService;
    private final CoaSpecService coaSpecService;

    public CompatibilityService(EquipmentService equipmentService, CoaSpecService coaSpecService) {
        this.equipmentService = equipmentService;
        this.coaSpecService = coaSpecService;
    }

    public CompatibilityCheckResponse checkCompatibility(CompatibilityCheckRequest request, String viewerEmail) {
        List<NormalizedComponent> components = new ArrayList<>();

        if (request.equipmentIds() != null && !request.equipmentIds().isEmpty()) {
            List<Long> uniqueIds = request.equipmentIds().stream().distinct().toList();
            List<EquipmentListing> listings = new ArrayList<>();
            for (Long id : uniqueIds) {
                listings.add(equipmentService.findVisibleListing(id, viewerEmail));
            }
            Map<Long, CoaSpecView> specMap = coaSpecService.getCoaSpecsByEquipmentIds(listings);
            for (EquipmentListing listing : listings) {
                components.add(fromCoaSpec(specMap.get(listing.getId())));
            }
        }

        if (request.customComponents() != null) {
            for (AdHocComponentSpec adHoc : request.customComponents()) {
                components.add(fromAdHoc(adHoc));
            }
        }

        if (components.isEmpty()) {
            return new CompatibilityCheckResponse(
                    CompatibilityStatus.INSUFFICIENT_INFO,
                    "Add at least two marketplace or custom components to run COA compatibility checks.",
                    0, 0, 1, 0, null, null, null, null,
                    List.of(new CompatibilityRuleFinding(
                            "EMPTY_SELECTION", "INFO", "INSUFFICIENT_INFO",
                            "No components selected",
                            "Select a controller, sensor, actuator, or power source to inspect voltage, bus, and pin budgets.",
                            List.of()
                    )),
                    List.of(),
                    DISCLAIMER
            );
        }

        boolean levelShifterIncluded = Boolean.TRUE.equals(request.levelShifterIncluded());
        List<CompatibilityRuleFinding> findings = new ArrayList<>();
        List<ComponentSpecAudit> audits = new ArrayList<>();

        List<NormalizedComponent> controllers = new ArrayList<>();
        List<NormalizedComponent> powerSupplies = new ArrayList<>();
        List<NormalizedComponent> drivers = new ArrayList<>();
        List<NormalizedComponent> motors = new ArrayList<>();
        List<NormalizedComponent> peripherals = new ArrayList<>();

        for (NormalizedComponent c : components) {
            String role = classifyRole(c);
            List<String> missing = detectMissingFields(c, role);
            audits.add(new ComponentSpecAudit(
                    c.name(), c.equipmentId(), role, missing.isEmpty(), missing
            ));
            switch (role) {
                case "CONTROLLER" -> controllers.add(c);
                case "POWER_SUPPLY" -> powerSupplies.add(c);
                case "MOTOR_DRIVER" -> drivers.add(c);
                case "MOTOR_ACTUATOR" -> {
                    motors.add(c);
                    peripherals.add(c);
                }
                default -> peripherals.add(c);
            }
        }

        // 1. Logic Level Voltage Check (3.3V vs 5.0V)
        evaluateLogicLevels(components, levelShifterIncluded, findings);

        // 2. Supply Voltage Range Check (Power rails vs Components)
        evaluateSupplyVoltages(powerSupplies, components, findings);

        // 3. Communication Interfaces (Controller buses vs Peripherals/Drivers)
        evaluateBusProtocols(controllers, peripherals, drivers, findings);

        // 4. GPIO Pin Budget
        Integer[] gpioTotals = evaluateGpioBudget(controllers, peripherals, drivers, findings);

        // 5. Current / Power Budget
        Integer[] currentTotals = evaluateCurrentBudget(controllers, powerSupplies, peripherals, drivers, findings);

        // 6. Motor & Driver Compatibility
        evaluateMotorDriverCompatibility(motors, drivers, findings);

        // 7. Connector Compatibility
        evaluateConnectors(powerSupplies, controllers, drivers, motors, findings);

        // 8. Missing Metadata Check
        List<ComponentSpecAudit> incompleteAudits = audits.stream().filter(a -> !a.completeCoaMetadata()).toList();
        if (!incompleteAudits.isEmpty()) {
            findings.add(new CompatibilityRuleFinding(
                    "MISSING_COA_SPECS",
                    "WARNING",
                    "INSUFFICIENT_INFO",
                    "Incomplete COA specifications on " + incompleteAudits.size() + " component(s)",
                    "Missing electrical/interface fields cannot be verified automatically and are never guessed: "
                            + incompleteAudits.stream()
                            .map(a -> a.componentName() + " [" + String.join(", ", a.missingFields()) + "]")
                            .collect(Collectors.joining("; ")),
                    incompleteAudits.stream().map(ComponentSpecAudit::componentName).toList()
            ));
        }

        int incompatibleCount = (int) findings.stream().filter(f -> "INCOMPATIBLE".equals(f.status())).count();
        int insufficientCount = (int) findings.stream().filter(f -> "INSUFFICIENT_INFO".equals(f.status())).count();
        int passCount = (int) findings.stream().filter(f -> "PASS".equals(f.status())).count();

        CompatibilityStatus overall;
        if (incompatibleCount > 0) {
            overall = CompatibilityStatus.INCOMPATIBLE;
        } else if (insufficientCount > 0 || components.size() < 2) {
            overall = CompatibilityStatus.INSUFFICIENT_INFO;
        } else {
            overall = CompatibilityStatus.COMPATIBLE;
        }

        String summary = switch (overall) {
            case INCOMPATIBLE -> incompatibleCount + " hardware conflict(s) detected across voltage, bus interface, GPIO, or power budgets.";
            case INSUFFICIENT_INFO -> "No hard conflict detected, but complete COA specs are missing for "
                    + Math.max(1, incompleteAudits.size()) + " item(s) — manual datasheet confirmation needed.";
            case COMPATIBLE -> "All evaluated logic-level, voltage rail, bus interface, GPIO pin, and current budget rules passed.";
            case NOT_CHECKED -> "Not checked.";
        };

        return new CompatibilityCheckResponse(
                overall,
                summary,
                components.size(),
                incompatibleCount,
                insufficientCount,
                passCount,
                gpioTotals[0],
                gpioTotals[1],
                currentTotals[0],
                currentTotals[1],
                findings,
                audits,
                DISCLAIMER
        );
    }

    private void evaluateLogicLevels(
            List<NormalizedComponent> components,
            boolean levelShifterIncluded,
            List<CompatibilityRuleFinding> findings
    ) {
        Map<BigDecimal, List<String>> byLogicLevel = new LinkedHashMap<>();
        for (NormalizedComponent c : components) {
            if (c.logicLevelV() != null) {
                BigDecimal key = c.logicLevelV().stripTrailingZeros();
                byLogicLevel.computeIfAbsent(key, ignored -> new ArrayList<>()).add(c.name());
            }
        }
        if (byLogicLevel.size() <= 1) {
            if (byLogicLevel.size() == 1) {
                BigDecimal voltage = byLogicLevel.keySet().iterator().next();
                findings.add(new CompatibilityRuleFinding(
                        "LOGIC_LEVEL_MATCH", "PASS", "PASS",
                        "Logic voltage levels align at " + voltage.toPlainString() + "V",
                        "All components with declared logic voltage operate at " + voltage.toPlainString() + "V.",
                        byLogicLevel.get(voltage)
                ));
            }
            return;
        }

        List<String> affected = components.stream()
                .filter(c -> c.logicLevelV() != null)
                .map(c -> c.name() + " (" + c.logicLevelV().stripTrailingZeros().toPlainString() + "V)")
                .toList();

        if (levelShifterIncluded) {
            findings.add(new CompatibilityRuleFinding(
                    "LOGIC_LEVEL_SHIFTED", "PASS", "PASS",
                    "Mixed logic voltages handled via declared bidirectional logic-level shifter",
                    "Detected multiple logic domains (" + String.join(", ", affected)
                            + "), bridged via explicit logic-level shifter selection.",
                    affected
            ));
        } else {
            findings.add(new CompatibilityRuleFinding(
                    "LOGIC_LEVEL_MISMATCH", "CRITICAL", "INCOMPATIBLE",
                    "Mixed 3.3V / 5.0V digital logic level mismatch",
                    "Direct connection between different digital logic levels (" + String.join(", ", affected)
                            + ") risks GPIO latch-up or pin damage on 3.3V-only controllers (e.g., ESP32 / Raspberry Pi) without a bidirectional level shifter.",
                    affected
            ));
        }
    }

    private void evaluateSupplyVoltages(
            List<NormalizedComponent> powerSupplies,
            List<NormalizedComponent> allComponents,
            List<CompatibilityRuleFinding> findings
    ) {
        if (powerSupplies.isEmpty()) {
            return;
        }
        for (NormalizedComponent psu : powerSupplies) {
            BigDecimal railV = psu.operatingVoltageV();
            if (railV == null) {
                continue;
            }
            List<String> incompatibleLoads = new ArrayList<>();
            for (NormalizedComponent load : allComponents) {
                if (load == psu) continue;
                BigDecimal minV = load.supplyVoltageMinV() != null ? load.supplyVoltageMinV() : load.operatingVoltageV();
                BigDecimal maxV = load.supplyVoltageMaxV() != null ? load.supplyVoltageMaxV() : load.operatingVoltageV();
                if (minV == null || maxV == null) continue;
                if (railV.compareTo(minV) < 0 || railV.compareTo(maxV) > 0) {
                    incompatibleLoads.add(load.name() + " (expects " + minV.stripTrailingZeros().toPlainString()
                            + "V–" + maxV.stripTrailingZeros().toPlainString() + "V)");
                }
            }
            if (!incompatibleLoads.isEmpty()) {
                findings.add(new CompatibilityRuleFinding(
                        "SUPPLY_VOLTAGE_OUT_OF_RANGE", "CRITICAL", "INCOMPATIBLE",
                        "Supply rail voltage mismatch with " + psu.name() + " (" + railV.stripTrailingZeros().toPlainString() + "V)",
                        "Power source " + psu.name() + " supplies " + railV.stripTrailingZeros().toPlainString()
                                + "V which falls outside safe input range for: " + String.join(", ", incompatibleLoads)
                                + ". Add a buck/boost regulator or dedicated rail.",
                        incompatibleLoads
                ));
            } else {
                findings.add(new CompatibilityRuleFinding(
                        "SUPPLY_VOLTAGE_ALIGNED", "PASS", "PASS",
                        "Power rail " + psu.name() + " (" + railV.stripTrailingZeros().toPlainString() + "V) within checked load tolerances",
                        "Checked component supply ranges accept " + railV.stripTrailingZeros().toPlainString() + "V.",
                        List.of(psu.name())
                ));
            }
        }
    }

    private void evaluateBusProtocols(
            List<NormalizedComponent> controllers,
            List<NormalizedComponent> peripherals,
            List<NormalizedComponent> drivers,
            List<CompatibilityRuleFinding> findings
    ) {
        if (controllers.isEmpty()) {
            return;
        }
        Set<String> controllerBuses = new LinkedHashSet<>();
        List<String> controllerNames = new ArrayList<>();
        for (NormalizedComponent c : controllers) {
            controllerBuses.addAll(c.interfaces());
            controllerNames.add(c.name());
        }
        if (controllerBuses.isEmpty()) {
            return;
        }

        List<NormalizedComponent> connectedDevices = new ArrayList<>(peripherals);
        connectedDevices.addAll(drivers);
        List<String> matched = new ArrayList<>();

        for (NormalizedComponent dev : connectedDevices) {
            if (dev.interfaces().isEmpty()) continue;
            // Analog sensors need native ANALOG or SPI/I2C external ADC
            boolean supportsAny = dev.interfaces().stream().anyMatch(controllerBuses::contains);
            boolean analogOnly = dev.interfaces().equals(List.of("ANALOG")) && !controllerBuses.contains("ANALOG");
            if (analogOnly || !supportsAny) {
                findings.add(new CompatibilityRuleFinding(
                        "INTERFACE_BUS_MISMATCH", "CRITICAL", "INCOMPATIBLE",
                        "Unsupported interface bus for " + dev.name(),
                        dev.name() + " requires " + String.join("/", dev.interfaces())
                                + ", whereas selected controller(s) [" + String.join(", ", controllerNames)
                                + "] expose [" + String.join(", ", controllerBuses) + "]."
                                + (analogOnly ? " Tip: Single-board computers like Raspberry Pi require an external SPI/I2C ADC module for analog signals." : ""),
                        List.of(dev.name())
                ));
            } else {
                matched.add(dev.name());
            }
        }
        if (!matched.isEmpty()) {
            findings.add(new CompatibilityRuleFinding(
                    "INTERFACE_BUS_MATCH", "PASS", "PASS",
                    "Communication bus interfaces verified for " + matched.size() + " peripheral(s)",
                    "Supported controller protocols cover " + String.join(", ", matched) + ".",
                    matched
            ));
        }
    }

    private Integer[] evaluateGpioBudget(
            List<NormalizedComponent> controllers,
            List<NormalizedComponent> peripherals,
            List<NormalizedComponent> drivers,
            List<CompatibilityRuleFinding> findings
    ) {
        int available = controllers.stream()
                .map(NormalizedComponent::gpioPinsAvailable)
                .filter(v -> v != null && v > 0)
                .mapToInt(Integer::intValue)
                .sum();
        int required = peripherals.stream()
                .map(NormalizedComponent::gpioPinsRequired)
                .filter(v -> v != null && v > 0)
                .mapToInt(Integer::intValue)
                .sum()
                + drivers.stream()
                .map(NormalizedComponent::gpioPinsRequired)
                .filter(v -> v != null && v > 0)
                .mapToInt(Integer::intValue)
                .sum();

        if (available > 0 && required > 0) {
            if (required > available) {
                findings.add(new CompatibilityRuleFinding(
                        "GPIO_PIN_EXHAUSTION", "CRITICAL", "INCOMPATIBLE",
                        "GPIO pin demand (" + required + ") exceeds available pins (" + available + ")",
                        "Combined peripheral/driver pin requirements exceed controller GPIO count. Use an I2C I/O expander or multiplexer.",
                        controllers.stream().map(NormalizedComponent::name).toList()
                ));
            } else {
                findings.add(new CompatibilityRuleFinding(
                        "GPIO_PIN_BUDGET_OK", "PASS", "PASS",
                        "GPIO pin budget sufficient (" + required + " required / " + available + " available)",
                        "Selected controllers provide enough GPIO pins with " + (available - required) + " spare pin(s).",
                        controllers.stream().map(NormalizedComponent::name).toList()
                ));
            }
        }
        return new Integer[]{required > 0 ? required : null, available > 0 ? available : null};
    }

    private Integer[] evaluateCurrentBudget(
            List<NormalizedComponent> controllers,
            List<NormalizedComponent> powerSupplies,
            List<NormalizedComponent> peripherals,
            List<NormalizedComponent> drivers,
            List<CompatibilityRuleFinding> findings
    ) {
        int totalDrawMa = 0;
        boolean anyDrawDeclared = false;
        for (NormalizedComponent c : controllers) {
            if (c.currentDrawMa() != null) { totalDrawMa += c.currentDrawMa(); anyDrawDeclared = true; }
        }
        for (NormalizedComponent c : peripherals) {
            if (c.currentDrawMa() != null) { totalDrawMa += c.currentDrawMa(); anyDrawDeclared = true; }
        }
        for (NormalizedComponent c : drivers) {
            if (c.currentDrawMa() != null) { totalDrawMa += c.currentDrawMa(); anyDrawDeclared = true; }
        }

        int supplyCapacityMa = powerSupplies.stream()
                .map(NormalizedComponent::maxOutputCurrentMa)
                .filter(v -> v != null && v > 0)
                .mapToInt(Integer::intValue)
                .sum();

        if (supplyCapacityMa == 0 && !controllers.isEmpty()) {
            // If no standalone PSU, evaluate peripherals powered directly by MCU regulated output capacity
            int controllerSupply = controllers.stream()
                    .map(NormalizedComponent::maxOutputCurrentMa)
                    .filter(v -> v != null && v > 0)
                    .mapToInt(Integer::intValue)
                    .sum();
            int peripheralDrawOnly = peripherals.stream()
                    .map(NormalizedComponent::currentDrawMa)
                    .filter(v -> v != null && v > 0)
                    .mapToInt(Integer::intValue)
                    .sum();
            if (controllerSupply > 0 && peripheralDrawOnly > 0) {
                if (peripheralDrawOnly > controllerSupply) {
                    findings.add(new CompatibilityRuleFinding(
                            "CURRENT_BUDGET_EXCEEDED", "CRITICAL", "INCOMPATIBLE",
                            "Peripheral load (" + peripheralDrawOnly + " mA) exceeds controller rail output (" + controllerSupply + " mA)",
                            "Powering connected sensors/actuators directly from controller onboard regulator exceeds safe output limit; add an external power rail.",
                            List.of()
                    ));
                } else {
                    findings.add(new CompatibilityRuleFinding(
                            "CURRENT_BUDGET_OK", "PASS", "PASS",
                            "Controller onboard current budget OK (" + peripheralDrawOnly + " mA / " + controllerSupply + " mA)",
                            "Onboard regulator capacity covers attached load current.",
                            List.of()
                    ));
                }
                return new Integer[]{peripheralDrawOnly, controllerSupply};
            }
        }

        if (anyDrawDeclared && supplyCapacityMa > 0) {
            if (totalDrawMa > supplyCapacityMa) {
                findings.add(new CompatibilityRuleFinding(
                        "CURRENT_BUDGET_EXCEEDED", "CRITICAL", "INCOMPATIBLE",
                        "Total load current (" + totalDrawMa + " mA) exceeds power supply limit (" + supplyCapacityMa + " mA)",
                        "Reduce peak simultaneous load or upgrade to a higher-current power supply / LiPo battery pack.",
                        powerSupplies.stream().map(NormalizedComponent::name).toList()
                ));
            } else {
                findings.add(new CompatibilityRuleFinding(
                        "CURRENT_BUDGET_OK", "PASS", "PASS",
                        "Power current budget safe (" + totalDrawMa + " mA / " + supplyCapacityMa + " mA)",
                        "Total steady-state current draw fits within declared supply limit.",
                        powerSupplies.stream().map(NormalizedComponent::name).toList()
                ));
            }
        }
        return new Integer[]{anyDrawDeclared ? totalDrawMa : null, supplyCapacityMa > 0 ? supplyCapacityMa : null};
    }

    private void evaluateMotorDriverCompatibility(
            List<NormalizedComponent> motors,
            List<NormalizedComponent> drivers,
            List<CompatibilityRuleFinding> findings
    ) {
        if (motors.isEmpty()) return;
        if (drivers.isEmpty()) {
            List<NormalizedComponent> unbuffered = motors.stream()
                    .filter(m -> !"SERVO".equalsIgnoreCase(m.motorType()))
                    .toList();
            List<NormalizedComponent> servos = motors.stream()
                    .filter(m -> "SERVO".equalsIgnoreCase(m.motorType()))
                    .toList();
            if (!unbuffered.isEmpty()) {
                findings.add(new CompatibilityRuleFinding(
                        "MISSING_MOTOR_DRIVER", "WARNING", "INCOMPATIBLE",
                        "Motor/actuator selected without dedicated driver module",
                        "Driving DC/stepper motors directly from microcontroller GPIO pins will overload I/O pins and cause permanent damage. Include an H-bridge or stepper driver.",
                        unbuffered.stream().map(NormalizedComponent::name).toList()
                ));
            }
            if (!servos.isEmpty()) {
                findings.add(new CompatibilityRuleFinding(
                        "SERVO_EXTERNAL_POWER_RECOMMENDED", "WARNING", "PASS",
                        "PWM servo includes internal driver; verify external power rail",
                        "Servo actuators (" + servos.stream().map(NormalizedComponent::name).collect(Collectors.joining(", "))
                                + ") accept low-current PWM control from controller GPIO, but should draw motor supply current from a dedicated 5V–6V servo rail rather than the MCU onboard regulator.",
                        servos.stream().map(NormalizedComponent::name).toList()
                ));
            }
            return;
        }
        for (NormalizedComponent motor : motors) {
            for (NormalizedComponent driver : drivers) {
                if (motor.motorType() != null && driver.motorType() != null
                        && !driver.motorType().equalsIgnoreCase("UNIVERSAL")
                        && !driver.motorType().equalsIgnoreCase(motor.motorType())) {
                    findings.add(new CompatibilityRuleFinding(
                            "MOTOR_TYPE_MISMATCH", "CRITICAL", "INCOMPATIBLE",
                            "Driver topology mismatch between " + driver.name() + " and " + motor.name(),
                            driver.name() + " supports " + driver.motorType() + " motors while "
                                    + motor.name() + " is rated as " + motor.motorType() + ".",
                            List.of(driver.name(), motor.name())
                    ));
                } else if (motor.operatingVoltageV() != null && driver.driverMaxVoltageV() != null
                        && motor.operatingVoltageV().compareTo(driver.driverMaxVoltageV()) > 0) {
                    findings.add(new CompatibilityRuleFinding(
                            "DRIVER_VOLTAGE_EXCEEDED", "CRITICAL", "INCOMPATIBLE",
                            motor.name() + " operating voltage exceeds " + driver.name() + " max voltage",
                            motor.operatingVoltageV() + "V exceeds driver rating " + driver.driverMaxVoltageV() + "V.",
                            List.of(driver.name(), motor.name())
                    ));
                } else if (motor.currentDrawMa() != null && driver.driverMaxCurrentA() != null
                        && BigDecimal.valueOf(motor.currentDrawMa()).compareTo(driver.driverMaxCurrentA().multiply(BigDecimal.valueOf(1000))) > 0) {
                    findings.add(new CompatibilityRuleFinding(
                            "DRIVER_CURRENT_EXCEEDED", "CRITICAL", "INCOMPATIBLE",
                            motor.name() + " current exceeds " + driver.name() + " rating",
                            motor.currentDrawMa() + " mA exceeds driver rating "
                                    + driver.driverMaxCurrentA().multiply(BigDecimal.valueOf(1000)).intValue() + " mA.",
                            List.of(driver.name(), motor.name())
                    ));
                } else {
                    findings.add(new CompatibilityRuleFinding(
                            "MOTOR_DRIVER_MATCH", "PASS", "PASS",
                            driver.name() + " compatible with " + motor.name(),
                            "Motor topology, voltage, and current limits satisfy declared driver ratings.",
                            List.of(driver.name(), motor.name())
                    ));
                }
            }
        }
    }

    private void evaluateConnectors(
            List<NormalizedComponent> powerSupplies,
            List<NormalizedComponent> controllers,
            List<NormalizedComponent> drivers,
            List<NormalizedComponent> motors,
            List<CompatibilityRuleFinding> findings
    ) {
        if (powerSupplies.isEmpty()) return;
        for (NormalizedComponent psu : powerSupplies) {
            if (psu.connectorType() == null) continue;
            List<NormalizedComponent> targets = new ArrayList<>();
            targets.addAll(controllers);
            targets.addAll(drivers);
            for (NormalizedComponent target : targets) {
                if (target.connectorType() == null || "NONE".equalsIgnoreCase(target.connectorType())) continue;
                if (!psu.connectorType().equalsIgnoreCase(target.connectorType())
                        && !isPassivePinAdaptable(psu.connectorType(), target.connectorType())) {
                    findings.add(new CompatibilityRuleFinding(
                            "CONNECTOR_ADAPTER_REQUIRED", "WARNING", "PASS",
                            "Power connector adapter note: " + psu.connectorType() + " vs " + target.connectorType(),
                            psu.name() + " uses " + psu.connectorType() + " while " + target.name()
                                    + " uses " + target.connectorType() + "; verify jumper/terminal adapter harness.",
                            List.of(psu.name(), target.name())
                    ));
                }
            }
        }
    }

    private boolean isPassivePinAdaptable(String a, String b) {
        Set<String> wireLevel = Set.of("HEADER_PINS", "TERMINAL_BLOCK", "JUMPER_WIRE");
        return wireLevel.contains(a.toUpperCase(Locale.ROOT)) && wireLevel.contains(b.toUpperCase(Locale.ROOT));
    }

    private String classifyRole(NormalizedComponent c) {
        String family = c.controllerFamily() != null ? c.controllerFamily().toUpperCase(Locale.ROOT) : "";
        String cat = c.categoryName() != null ? c.categoryName().toUpperCase(Locale.ROOT) : "";
        String name = c.name().toUpperCase(Locale.ROOT);
        if (family.contains("DRIVER") || c.driverMaxCurrentA() != null || name.contains("L298") || name.contains("DRIVER")) {
            return "MOTOR_DRIVER";
        }
        if (c.motorType() != null && !"NONE".equalsIgnoreCase(c.motorType())) {
            return "MOTOR_ACTUATOR";
        }
        if (family.contains("POWER") || cat.contains("POWER") || c.powerSourceType() != null && (c.maxOutputCurrentMa() != null && (c.gpioPinsAvailable() == null || c.gpioPinsAvailable() == 0))) {
            return "POWER_SUPPLY";
        }
        if (family.contains("ARDUINO") || family.contains("ESP") || family.contains("RASPBERRY") || family.contains("STM")
                || cat.contains("MICROCONTROLLER") || cat.contains("SINGLE BOARD")
                || (c.gpioPinsAvailable() != null && c.gpioPinsAvailable() > 0)) {
            return "CONTROLLER";
        }
        return "PERIPHERAL";
    }

    private List<String> detectMissingFields(NormalizedComponent c, String role) {
        List<String> missing = new ArrayList<>();
        if (c.operatingVoltageV() == null && c.supplyVoltageMinV() == null) {
            missing.add("operatingVoltageV");
        }
        switch (role) {
            case "CONTROLLER" -> {
                if (c.logicLevelV() == null) missing.add("logicLevelV");
                if (c.interfaces().isEmpty()) missing.add("communicationInterfaces");
                if (c.gpioPinsAvailable() == null) missing.add("gpioPinsAvailable");
            }
            case "POWER_SUPPLY" -> {
                if (c.maxOutputCurrentMa() == null) missing.add("maxOutputCurrentMa");
            }
            case "MOTOR_DRIVER" -> {
                if (c.logicLevelV() == null) missing.add("logicLevelV");
                if (c.driverMaxVoltageV() == null) missing.add("driverMaxVoltageV");
                if (c.driverMaxCurrentA() == null) missing.add("driverMaxCurrentA");
            }
            default -> {
                if (c.logicLevelV() == null && !"MOTOR_ACTUATOR".equals(role)) missing.add("logicLevelV");
                if (c.interfaces().isEmpty() && !"MOTOR_ACTUATOR".equals(role)) missing.add("communicationInterfaces");
            }
        }
        return missing;
    }

    private NormalizedComponent fromCoaSpec(CoaSpecView spec) {
        return new NormalizedComponent(
                spec.equipmentId(),
                spec.equipmentName(),
                spec.categoryName(),
                spec.controllerFamily(),
                spec.operatingVoltageV(),
                spec.supplyVoltageMinV(),
                spec.supplyVoltageMaxV(),
                spec.logicLevelV(),
                spec.currentDrawMa(),
                spec.maxOutputCurrentMa(),
                spec.communicationInterfaces() != null ? spec.communicationInterfaces() : List.of(),
                spec.gpioPinsRequired(),
                spec.gpioPinsAvailable(),
                spec.powerSourceType(),
                spec.motorType(),
                spec.driverMaxVoltageV(),
                spec.driverMaxCurrentA(),
                spec.connectorType()
        );
    }

    private NormalizedComponent fromAdHoc(AdHocComponentSpec adHoc) {
        List<String> buses = adHoc.communicationInterfaces() == null
                ? List.of()
                : adHoc.communicationInterfaces().stream()
                .flatMap(token -> CoaSpecService.parseInterfaces(token).stream())
                .distinct()
                .toList();
        return new NormalizedComponent(
                null,
                adHoc.name().trim(),
                "Custom Component",
                adHoc.controllerFamily(),
                adHoc.operatingVoltageV(),
                adHoc.supplyVoltageMinV(),
                adHoc.supplyVoltageMaxV(),
                adHoc.logicLevelV(),
                adHoc.currentDrawMa(),
                adHoc.maxOutputCurrentMa(),
                buses,
                adHoc.gpioPinsRequired(),
                adHoc.gpioPinsAvailable(),
                adHoc.powerSourceType(),
                adHoc.motorType(),
                adHoc.driverMaxVoltageV(),
                adHoc.driverMaxCurrentA(),
                adHoc.connectorType()
        );
    }

    private record NormalizedComponent(
            Long equipmentId,
            String name,
            String categoryName,
            String controllerFamily,
            BigDecimal operatingVoltageV,
            BigDecimal supplyVoltageMinV,
            BigDecimal supplyVoltageMaxV,
            BigDecimal logicLevelV,
            Integer currentDrawMa,
            Integer maxOutputCurrentMa,
            List<String> interfaces,
            Integer gpioPinsRequired,
            Integer gpioPinsAvailable,
            String powerSourceType,
            String motorType,
            BigDecimal driverMaxVoltageV,
            BigDecimal driverMaxCurrentA,
            String connectorType
    ) {}
}
