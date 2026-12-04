package com.protopool.engineering.service;

import com.protopool.booking.dto.BookingDtos.AvailabilityResponse;
import com.protopool.booking.service.BookingAvailabilityService;
import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.ResourceNotFoundException;
import com.protopool.engineering.dto.EngineeringDtos.CoaSpecView;
import com.protopool.engineering.dto.EngineeringDtos.CompatibilityCheckRequest;
import com.protopool.engineering.dto.EngineeringDtos.CompatibilityCheckResponse;
import com.protopool.engineering.dto.EngineeringDtos.CustomBomRequirement;
import com.protopool.engineering.dto.EngineeringDtos.GeneratedBomSlotResult;
import com.protopool.engineering.dto.EngineeringDtos.MatchedEquipmentOption;
import com.protopool.engineering.dto.EngineeringDtos.ProjectCostComparison;
import com.protopool.engineering.dto.EngineeringDtos.ProjectGenerateRequest;
import com.protopool.engineering.dto.EngineeringDtos.ProjectGenerateResponse;
import com.protopool.engineering.dto.EngineeringDtos.ProjectPlanItemInput;
import com.protopool.engineering.dto.EngineeringDtos.ProjectPlanItemView;
import com.protopool.engineering.dto.EngineeringDtos.ProjectPlanView;
import com.protopool.engineering.dto.EngineeringDtos.ProjectTemplateSlot;
import com.protopool.engineering.dto.EngineeringDtos.ProjectTemplateView;
import com.protopool.engineering.dto.EngineeringDtos.SaveProjectPlanRequest;
import com.protopool.engineering.model.CompatibilityStatus;
import com.protopool.engineering.model.OptimizerMode;
import com.protopool.engineering.model.ProjectPlan;
import com.protopool.engineering.model.ProjectPlanItem;
import com.protopool.engineering.repository.ProjectPlanRepository;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.service.InventoryService;
import com.protopool.user.model.User;
import com.protopool.user.service.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Smart Robotics & IoT Project Builder service: deterministic project starter templates,
 * real marketplace BOM matching, transparent rental-vs-purchase cost comparison, and student plan CRUD.
 */
@Service
@Transactional(readOnly = true)
public class ProjectBuilderService {

    private final List<ProjectTemplateView> templates = List.of(
            new ProjectTemplateView(
                    "AUTONOMOUS_ROVER",
                    "Autonomous Obstacle-Avoiding Rover",
                    "Autonomous Robotics",
                    "4-wheel mobile robot using ultrasonic/ranging feedback, H-bridge drive control, and portable power.",
                    new BigDecimal("1800.00"),
                    7,
                    List.of(
                            new ProjectTemplateSlot("Main Controller", "Microcontrollers", List.of("arduino", "uno", "esp32", "stm32"), 1, true, 100, "Computes sensor distance loop and motor PWM drive signals."),
                            new ProjectTemplateSlot("Distance Sensor", "Sensors", List.of("ultrasonic", "hc-sr04", "lidar", "tof", "sensor"), 1, true, 90, "Detects obstacles ahead of chassis."),
                            new ProjectTemplateSlot("Motor Driver", "Motors and Motor Drivers", List.of("l298", "motor driver", "driver", "h-bridge"), 1, true, 95, "Safely isolates controller GPIO pins from motor inductive current."),
                            new ProjectTemplateSlot("Power Supply / Battery", "Power Supply and Batteries", List.of("battery", "lipo", "power", "supply"), 1, true, 85, "Supplies separate current rail for actuators and logic.")
                    )
            ),
            new ProjectTemplateView(
                    "IOT_GREENHOUSE",
                    "IoT Smart Greenhouse Telemetry Node",
                    "IoT & Environmental Sensing",
                    "WiFi microcontroller node sampling temperature/humidity/air sensors with relay/oscilloscope bench debug.",
                    new BigDecimal("1400.00"),
                    10,
                    List.of(
                            new ProjectTemplateSlot("WiFi Microcontroller", "Microcontrollers", List.of("esp32", "esp8266", "wifi", "iot"), 1, true, 100, "Collects sensor readings and publishes MQTT/HTTP telemetry."),
                            new ProjectTemplateSlot("Environmental Sensor", "Sensors", List.of("dht", "bme", "temp", "humidity", "sensor"), 1, true, 90, "Measures ambient temperature, humidity, or moisture."),
                            new ProjectTemplateSlot("Wireless / IoT Module", "IoT Modules", List.of("iot", "lora", "relay", "module"), 1, false, 60, "Optional relay or long-range telemetry breakout."),
                            new ProjectTemplateSlot("Bench Power / Debug Supply", "Power Supply and Batteries", List.of("power", "supply", "usb", "battery"), 1, true, 75, "Stabilizes continuous WiFi transmission current spikes.")
                    )
            ),
            new ProjectTemplateView(
                    "ROBOTIC_ARM_CONTROL",
                    "Multi-Axis Servo Robotic Arm Cell",
                    "Mechatronics & Actuation",
                    "Precision PWM actuator bench setup with microcontroller, servo/stepper drives, and bench multimeter.",
                    new BigDecimal("2200.00"),
                    7,
                    List.of(
                            new ProjectTemplateSlot("Motion Controller", "Microcontrollers", List.of("arduino", "mega", "esp32", "controller"), 1, true, 100, "Generates synchronized PWM joint trajectories."),
                            new ProjectTemplateSlot("Robotic Arm / Actuators", "Robotics Kits", List.of("arm", "servo", "stepper", "kit", "robotics"), 1, true, 95, "Articulated links or precision actuators."),
                            new ProjectTemplateSlot("High-Current Bench PSU", "Power Supply and Batteries", List.of("power supply", "psu", "bench", "battery"), 1, true, 90, "Handles peak multi-servo stall currents safely."),
                            new ProjectTemplateSlot("Diagnostic Instrument", "Laboratory Equipment", List.of("oscilloscope", "multimeter", "logic", "bench"), 1, false, 65, "Verifies PWM pulse timing and current draw.")
                    )
            ),
            new ProjectTemplateView(
                    "EDGE_VISION_NODE",
                    "Raspberry Pi Edge Robotics Compute Rig",
                    "Embedded Linux & Vision",
                    "Single-board computer running OpenCV / ROS2 telemetry paired with sensors and diagnostic tools.",
                    new BigDecimal("2500.00"),
                    7,
                    List.of(
                            new ProjectTemplateSlot("Single-Board Computer", "Single Board Computers", List.of("raspberry", "pi", "jetson", "sbc"), 1, true, 100, "Runs Linux vision/ROS pipelines."),
                            new ProjectTemplateSlot("Vision / Ranging Sensor", "Sensors", List.of("camera", "lidar", "sensor", "imu"), 1, true, 85, "Feeds spatial or visual frames into edge node."),
                            new ProjectTemplateSlot("Lab Test Equipment", "Laboratory Equipment", List.of("oscilloscope", "multimeter", "soldering"), 1, false, 60, "Bench debugging and harness testing."),
                            new ProjectTemplateSlot("5V High-Current Power", "Power Supply and Batteries", List.of("power", "supply", "battery"), 1, true, 85, "Prevents SBC brownouts during inference peaks.")
                    )
            )
    );

    private final EquipmentService equipmentService;
    private final InventoryService inventoryService;
    private final BookingAvailabilityService availabilityService;
    private final CoaSpecService coaSpecService;
    private final CompatibilityService compatibilityService;
    private final ProjectPlanRepository projectPlanRepository;
    private final UserService userService;

    public ProjectBuilderService(
            EquipmentService equipmentService,
            InventoryService inventoryService,
            BookingAvailabilityService availabilityService,
            CoaSpecService coaSpecService,
            CompatibilityService compatibilityService,
            ProjectPlanRepository projectPlanRepository,
            UserService userService
    ) {
        this.equipmentService = equipmentService;
        this.inventoryService = inventoryService;
        this.availabilityService = availabilityService;
        this.coaSpecService = coaSpecService;
        this.compatibilityService = compatibilityService;
        this.projectPlanRepository = projectPlanRepository;
        this.userService = userService;
    }

    public List<ProjectTemplateView> listTemplates() {
        return templates;
    }

    public ProjectGenerateResponse generateProjectPlan(ProjectGenerateRequest request, String viewerEmail) {
        int rentalDays = resolveRentalDays(request.rentalDays(), request.startDate(), request.endDate());
        ProjectTemplateView selectedTemplate = templates.stream()
                .filter(t -> t.templateKey().equalsIgnoreCase(request.templateKey()))
                .findFirst()
                .orElse(null);

        List<CustomBomRequirement> effectiveSlots = resolveSlots(selectedTemplate, request.customSlots());
        if (effectiveSlots.isEmpty()) {
            throw new BadRequestException("Select a valid project template or provide at least one custom BOM requirement.");
        }

        List<EquipmentListing> activeListings = equipmentService.listActiveMarketplaceEntities();
        Map<Long, Integer> stockMap = inventoryService.resolveAvailableQuantities(
                activeListings.stream().map(EquipmentListing::getId).toList()
        );
        Map<Long, CoaSpecView> coaMap = coaSpecService.getCoaSpecsByEquipmentIds(activeListings);
        Map<Long, AvailabilityResponse> dateCache = new HashMap<>();

        List<GeneratedBomSlotResult> bomResults = new ArrayList<>();
        List<Long> matchedEquipmentIds = new ArrayList<>();

        BigDecimal totalRentalSubtotal = BigDecimal.ZERO;
        BigDecimal totalDeposit = BigDecimal.ZERO;
        BigDecimal totalSourcedPurchase = BigDecimal.ZERO;
        BigDecimal rentalOnSourcedSubset = BigDecimal.ZERO;
        int sourcedPurchaseCount = 0;
        int matchedItemCount = 0;

        for (CustomBomRequirement slotReq : effectiveSlots) {
            int qty = slotReq.quantity() != null ? slotReq.quantity() : 1;
            boolean required = slotReq.required() == null || slotReq.required();
            int priority = slotReq.priorityScore() != null ? slotReq.priorityScore() : (required ? 90 : 50);

            List<MatchedEquipmentOption> candidates = matchCatalogForSlot(
                    slotReq, selectedTemplate, qty, rentalDays, request.startDate(), request.endDate(),
                    activeListings, stockMap, coaMap, dateCache, viewerEmail
            );

            MatchedEquipmentOption recommended = candidates.isEmpty() ? null : candidates.get(0);
            List<MatchedEquipmentOption> alternatives = candidates.size() > 1
                    ? candidates.subList(1, Math.min(4, candidates.size()))
                    : List.of();

            if (recommended != null) {
                matchedEquipmentIds.add(recommended.equipmentId());
                matchedItemCount++;
                totalRentalSubtotal = totalRentalSubtotal.add(recommended.rentalSubtotalForPlan());
                totalDeposit = totalDeposit.add(recommended.unitDeposit().multiply(BigDecimal.valueOf(qty)));

                BigDecimal purchasePriceUnit = slotReq.userPurchasePriceInr() != null
                        ? slotReq.userPurchasePriceInr()
                        : recommended.referencePurchasePriceInr();
                if (purchasePriceUnit != null) {
                    sourcedPurchaseCount++;
                    totalSourcedPurchase = totalSourcedPurchase.add(
                            purchasePriceUnit.multiply(BigDecimal.valueOf(qty))
                    );
                    rentalOnSourcedSubset = rentalOnSourcedSubset.add(recommended.rentalSubtotalForPlan());
                }
            }

            bomResults.add(new GeneratedBomSlotResult(
                    slotReq.slotName(),
                    required,
                    qty,
                    priority,
                    recommended,
                    alternatives,
                    slotReq.userPurchasePriceInr(),
                    recommended == null,
                    recommended == null
                            ? "No active marketplace listing currently matches '" + slotReq.slotName() + "' with required stock."
                            : "Matched from active ProtoPool catalog: " + recommended.equipmentName()
            ));
        }

        totalRentalSubtotal = totalRentalSubtotal.setScale(2, RoundingMode.HALF_UP);
        totalDeposit = totalDeposit.setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalOutlay = totalRentalSubtotal.add(totalDeposit).setScale(2, RoundingMode.HALF_UP);
        BigDecimal finalPurchaseTotal = sourcedPurchaseCount > 0 ? totalSourcedPurchase.setScale(2, RoundingMode.HALF_UP) : null;
        BigDecimal savings = sourcedPurchaseCount > 0
                ? totalSourcedPurchase.subtract(rentalOnSourcedSubset).setScale(2, RoundingMode.HALF_UP)
                : null;

        String purchaseNote = sourcedPurchaseCount == 0
                ? "No verified retail purchase reference prices exist yet for matched items. Enter custom purchase prices to compare rent-vs-buy."
                : "Purchase total covers " + sourcedPurchaseCount + " of " + matchedItemCount
                + " matched item(s) using recorded COA purchase references or user-entered retail prices.";

        boolean withinBudget = totalRentalSubtotal.compareTo(request.targetBudgetInr()) <= 0;
        ProjectCostComparison costComparison = new ProjectCostComparison(
                rentalDays, totalRentalSubtotal, totalDeposit, totalOutlay,
                finalPurchaseTotal, sourcedPurchaseCount, matchedItemCount,
                savings, purchaseNote, withinBudget
        );

        CompatibilityCheckResponse compatPreview = matchedEquipmentIds.isEmpty()
                ? null
                : compatibilityService.checkCompatibility(
                        new CompatibilityCheckRequest(matchedEquipmentIds, List.of(), false), viewerEmail
                );

        String title = request.projectTitle() != null && !request.projectTitle().isBlank()
                ? request.projectTitle().trim()
                : (selectedTemplate != null ? selectedTemplate.title() : "Custom Robotics Build");
        String category = request.projectCategory() != null && !request.projectCategory().isBlank()
                ? request.projectCategory().trim()
                : (selectedTemplate != null ? selectedTemplate.projectCategory() : "Custom Robotics");

        return new ProjectGenerateResponse(
                title,
                selectedTemplate != null ? selectedTemplate.templateKey() : "CUSTOM_PROJECT",
                category,
                request.requirementsNotes(),
                request.targetBudgetInr().setScale(2, RoundingMode.HALF_UP),
                rentalDays,
                request.startDate(),
                request.endDate(),
                bomResults,
                costComparison,
                compatPreview
        );
    }

    @Transactional
    public ProjectPlanView savePlan(SaveProjectPlanRequest request, String studentEmail) {
        User student = userService.getUserByEmail(studentEmail);
        ProjectPlan plan = new ProjectPlan();
        plan.setStudentId(student.getId());
        applyPlanUpdates(plan, request, studentEmail);
        ProjectPlan saved = projectPlanRepository.saveAndFlush(plan);
        return toView(saved, studentEmail);
    }

    public List<ProjectPlanView> listStudentPlans(String studentEmail) {
        User student = userService.getUserByEmail(studentEmail);
        return projectPlanRepository.findByStudentIdOrderByUpdatedAtDesc(student.getId())
                .stream()
                .map(p -> toView(p, studentEmail))
                .toList();
    }

    public ProjectPlanView getStudentPlan(Long planId, String studentEmail) {
        User student = userService.getUserByEmail(studentEmail);
        ProjectPlan plan = projectPlanRepository.findWithItemsByIdAndStudentId(planId, student.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Project plan not found: " + planId));
        return toView(plan, studentEmail);
    }

    @Transactional
    public ProjectPlanView updatePlan(Long planId, SaveProjectPlanRequest request, String studentEmail) {
        User student = userService.getUserByEmail(studentEmail);
        ProjectPlan plan = projectPlanRepository.findWithItemsByIdAndStudentId(planId, student.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Project plan not found: " + planId));
        applyPlanUpdates(plan, request, studentEmail);
        ProjectPlan saved = projectPlanRepository.saveAndFlush(plan);
        return toView(saved, studentEmail);
    }

    @Transactional
    public void deletePlan(Long planId, String studentEmail) {
        User student = userService.getUserByEmail(studentEmail);
        ProjectPlan plan = projectPlanRepository.findWithItemsByIdAndStudentId(planId, student.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Project plan not found: " + planId));
        projectPlanRepository.delete(plan);
    }

    private void applyPlanUpdates(ProjectPlan plan, SaveProjectPlanRequest request, String viewerEmail) {
        int rentalDays = resolveRentalDays(request.rentalDays(), request.plannedStartDate(), request.plannedEndDate());
        plan.setTitle(request.title().trim());
        plan.setTemplateKey(request.templateKey() != null ? request.templateKey().trim() : null);
        plan.setProjectCategory(request.projectCategory().trim());
        plan.setRequirementsNotes(request.requirementsNotes() != null ? request.requirementsNotes().trim() : null);
        plan.setTargetBudgetInr(request.targetBudgetInr().setScale(2, RoundingMode.HALF_UP));
        plan.setRentalDays(rentalDays);
        plan.setPlannedStartDate(request.plannedStartDate());
        plan.setPlannedEndDate(request.plannedEndDate());
        plan.setOptimizerMode(request.optimizerMode() != null ? request.optimizerMode() : OptimizerMode.MANUAL);

        List<ProjectPlanItem> newItems = new ArrayList<>();
        List<Long> equipmentIds = new ArrayList<>();
        BigDecimal rentalSubtotal = BigDecimal.ZERO;
        BigDecimal depositTotal = BigDecimal.ZERO;
        BigDecimal purchaseTotal = BigDecimal.ZERO;
        BigDecimal rentalOnSourced = BigDecimal.ZERO;
        boolean anyPurchaseRef = false;

        List<Long> requestedEqIds = request.items().stream()
                .map(ProjectPlanItemInput::equipmentId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, EquipmentListing> listingMap = new HashMap<>();
        for (Long eqId : requestedEqIds) {
            listingMap.put(eqId, equipmentService.findVisibleListing(eqId, viewerEmail));
        }
        Map<Long, CoaSpecView> coaMap = coaSpecService.getCoaSpecsByEquipmentIds(listingMap.values());

        for (ProjectPlanItemInput itemIn : request.items()) {
            ProjectPlanItem item = new ProjectPlanItem();
            item.setComponentSlot(itemIn.componentSlot().trim());
            item.setQuantity(itemIn.quantity() != null ? itemIn.quantity() : 1);
            item.setRequiredItem(itemIn.requiredItem() == null || itemIn.requiredItem());
            item.setNotes(itemIn.notes() != null ? itemIn.notes().trim() : null);

            if (itemIn.equipmentId() != null) {
                EquipmentListing listing = listingMap.get(itemIn.equipmentId());
                CoaSpecView coa = coaMap.get(listing.getId());
                equipmentIds.add(listing.getId());
                item.setEquipmentId(listing.getId());
                item.setCustomItemName(listing.getName());
                item.setUnitDailyRateSnapshot(listing.getDailyRate().setScale(2, RoundingMode.HALF_UP));
                BigDecimal dep = listing.getDeposit() != null ? listing.getDeposit().setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
                item.setUnitDepositSnapshot(dep);
                BigDecimal lineRent = listing.getDailyRate()
                        .multiply(BigDecimal.valueOf(rentalDays))
                        .multiply(BigDecimal.valueOf(item.getQuantity()));
                rentalSubtotal = rentalSubtotal.add(lineRent);
                depositTotal = depositTotal.add(dep.multiply(BigDecimal.valueOf(item.getQuantity())));

                BigDecimal purRef = itemIn.userPurchasePriceInr() != null
                        ? itemIn.userPurchasePriceInr().setScale(2, RoundingMode.HALF_UP)
                        : (coa != null && coa.referencePurchasePriceInr() != null
                        ? coa.referencePurchasePriceInr().setScale(2, RoundingMode.HALF_UP)
                        : null);
                item.setReferencePurchasePriceSnapshot(purRef);
                if (purRef != null) {
                    anyPurchaseRef = true;
                    purchaseTotal = purchaseTotal.add(purRef.multiply(BigDecimal.valueOf(item.getQuantity())));
                    rentalOnSourced = rentalOnSourced.add(lineRent);
                }
            } else {
                item.setEquipmentId(null);
                item.setCustomItemName(itemIn.customItemName() != null ? itemIn.customItemName().trim() : item.getComponentSlot());
                item.setUnitDailyRateSnapshot(BigDecimal.ZERO);
                item.setUnitDepositSnapshot(BigDecimal.ZERO);
                item.setReferencePurchasePriceSnapshot(
                        itemIn.userPurchasePriceInr() != null ? itemIn.userPurchasePriceInr().setScale(2, RoundingMode.HALF_UP) : null
                );
                if (item.getReferencePurchasePriceSnapshot() != null) {
                    anyPurchaseRef = true;
                    purchaseTotal = purchaseTotal.add(
                            item.getReferencePurchasePriceSnapshot().multiply(BigDecimal.valueOf(item.getQuantity()))
                    );
                }
            }
            newItems.add(item);
        }

        plan.replaceItems(newItems);
        plan.setEstimatedRentalSubtotal(rentalSubtotal.setScale(2, RoundingMode.HALF_UP));
        plan.setEstimatedDepositTotal(depositTotal.setScale(2, RoundingMode.HALF_UP));
        plan.setEstimatedPurchaseTotal(anyPurchaseRef ? purchaseTotal.setScale(2, RoundingMode.HALF_UP) : null);
        plan.setEstimatedSavingsInr(anyPurchaseRef
                ? purchaseTotal.subtract(rentalOnSourced).setScale(2, RoundingMode.HALF_UP)
                : null);

        if (request.compatibilityStatus() != null) {
            plan.setCompatibilityStatus(request.compatibilityStatus());
        } else if (!equipmentIds.isEmpty()) {
            CompatibilityCheckResponse check = compatibilityService.checkCompatibility(
                    new CompatibilityCheckRequest(equipmentIds, List.of(), false), viewerEmail
            );
            plan.setCompatibilityStatus(check.status());
        } else {
            plan.setCompatibilityStatus(CompatibilityStatus.NOT_CHECKED);
        }
    }

    private ProjectPlanView toView(ProjectPlan plan, String viewerEmail) {
        List<Long> eqIds = plan.getItems().stream()
                .map(ProjectPlanItem::getEquipmentId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, EquipmentListing> listingsById = new HashMap<>();
        for (Long id : eqIds) {
            try {
                listingsById.put(id, equipmentService.findVisibleListing(id, viewerEmail));
            } catch (Exception ignored) {
                // Equipment may have become inactive after snapshot
            }
        }

        List<ProjectPlanItemView> itemViews = plan.getItems().stream().map(item -> {
            EquipmentListing l = item.getEquipmentId() != null ? listingsById.get(item.getEquipmentId()) : null;
            BigDecimal lineRent = item.getUnitDailyRateSnapshot()
                    .multiply(BigDecimal.valueOf(plan.getRentalDays()))
                    .multiply(BigDecimal.valueOf(item.getQuantity()))
                    .setScale(2, RoundingMode.HALF_UP);
            return new ProjectPlanItemView(
                    item.getId(),
                    item.getComponentSlot(),
                    item.getEquipmentId(),
                    l != null ? l.getName() : item.getCustomItemName(),
                    l != null ? l.getCategory().getName() : "Custom / Unlinked",
                    item.getCustomItemName(),
                    item.getQuantity(),
                    item.isRequiredItem(),
                    item.getUnitDailyRateSnapshot(),
                    item.getUnitDepositSnapshot(),
                    lineRent,
                    item.getReferencePurchasePriceSnapshot(),
                    item.getNotes()
            );
        }).toList();

        return new ProjectPlanView(
                plan.getId(),
                plan.getStudentId(),
                plan.getTitle(),
                plan.getTemplateKey(),
                plan.getProjectCategory(),
                plan.getRequirementsNotes(),
                plan.getTargetBudgetInr(),
                plan.getRentalDays(),
                plan.getPlannedStartDate(),
                plan.getPlannedEndDate(),
                plan.getEstimatedRentalSubtotal(),
                plan.getEstimatedDepositTotal(),
                plan.getEstimatedPurchaseTotal(),
                plan.getEstimatedSavingsInr(),
                plan.getOptimizerMode(),
                plan.getCompatibilityStatus(),
                itemViews,
                plan.getCreatedAt(),
                plan.getUpdatedAt()
        );
    }

    private List<CustomBomRequirement> resolveSlots(
            ProjectTemplateView template,
            List<CustomBomRequirement> customSlots
    ) {
        if (customSlots != null && !customSlots.isEmpty()) {
            return customSlots;
        }
        if (template == null) {
            return List.of();
        }
        return template.slots().stream()
                .map(s -> new CustomBomRequirement(
                        s.slotName(),
                        s.preferredCategory(),
                        String.join(" ", s.searchKeywords()),
                        s.defaultQuantity(),
                        s.required(),
                        s.priorityScore(),
                        null
                ))
                .toList();
    }

    private List<MatchedEquipmentOption> matchCatalogForSlot(
            CustomBomRequirement slot,
            ProjectTemplateView template,
            int qty,
            int rentalDays,
            LocalDate startDate,
            LocalDate endDate,
            List<EquipmentListing> allActive,
            Map<Long, Integer> stockMap,
            Map<Long, CoaSpecView> coaMap,
            Map<Long, AvailabilityResponse> dateCache,
            String viewerEmail
    ) {
        List<String> keywords = new ArrayList<>();
        if (slot.keyword() != null && !slot.keyword().isBlank()) {
            for (String t : slot.keyword().toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
                if (t.length() >= 2) keywords.add(t);
            }
        }
        if (template != null) {
            template.slots().stream()
                    .filter(s -> s.slotName().equalsIgnoreCase(slot.slotName()))
                    .findFirst()
                    .ifPresent(s -> keywords.addAll(s.searchKeywords()));
        }
        for (String t : slot.slotName().toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (t.length() >= 3) keywords.add(t);
        }

        String preferredCategory = slot.preferredCategory() != null ? slot.preferredCategory().toLowerCase(Locale.ROOT) : "";
        record ScoredMatch(MatchedEquipmentOption option, int score) {}
        List<ScoredMatch> scored = new ArrayList<>();

        for (EquipmentListing listing : allActive) {
            int stock = stockMap.getOrDefault(listing.getId(), listing.getQuantity());
            if ((startDate == null || endDate == null) && stock < qty) {
                continue;
            }

            int score = 0;
            String catLower = listing.getCategory().getName().toLowerCase(Locale.ROOT);
            if (!preferredCategory.isBlank() && catLower.contains(preferredCategory)) {
                score += 45;
            }
            String text = (listing.getName() + " " + (listing.getBrand() != null ? listing.getBrand() : "")
                    + " " + (listing.getModel() != null ? listing.getModel() : "")
                    + " " + listing.getDescription()).toLowerCase(Locale.ROOT);
            int kwHits = 0;
            for (String kw : keywords) {
                if (text.contains(kw)) {
                    kwHits++;
                }
            }
            score += Math.min(60, kwHits * 20);
            if (score < 20) continue;

            Boolean dateAvail = null;
            if (startDate != null && endDate != null) {
                AvailabilityResponse avail = dateCache.computeIfAbsent(
                        listing.getId(),
                        id -> availabilityService.checkAvailability(id, startDate, endDate, 1, viewerEmail)
                );
                dateAvail = avail.availableQuantity() >= qty;
                if (dateAvail) score += 10;
                else score -= 15;
            }

            BigDecimal subtotal = listing.getDailyRate()
                    .multiply(BigDecimal.valueOf(rentalDays))
                    .multiply(BigDecimal.valueOf(qty))
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal depositUnit = listing.getDeposit() != null ? listing.getDeposit().setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            BigDecimal withDeposit = subtotal.add(depositUnit.multiply(BigDecimal.valueOf(qty))).setScale(2, RoundingMode.HALF_UP);
            CoaSpecView coa = coaMap.get(listing.getId());

            String reason = (score >= 60 ? "Strong category + keyword match" : "Catalog category/keyword match")
                    + (Boolean.TRUE.equals(dateAvail) ? " · Available on selected dates"
                    : Boolean.FALSE.equals(dateAvail) ? " · Unavailable on selected dates (waitlist/alt needed)" : "");

            scored.add(new ScoredMatch(new MatchedEquipmentOption(
                    listing.getId(),
                    listing.getName(),
                    listing.getCategory().getName(),
                    listing.getOwner().getFullName(),
                    listing.getLocation(),
                    listing.getDailyRate().setScale(2, RoundingMode.HALF_UP),
                    depositUnit,
                    subtotal,
                    withDeposit,
                    coa != null ? coa.referencePurchasePriceInr() : null,
                    coa != null ? coa.purchasePriceSource() : null,
                    listing.getReplacementCost(),
                    stock,
                    dateAvail,
                    score,
                    reason
            ), score));
        }

        return scored.stream()
                .sorted(Comparator.comparingInt(ScoredMatch::score).reversed()
                        .thenComparing(m -> m.option().dailyRate()))
                .map(ScoredMatch::option)
                .collect(Collectors.toList());
    }

    private int resolveRentalDays(Integer explicitDays, LocalDate startDate, LocalDate endDate) {
        if (startDate != null || endDate != null) {
            if (startDate == null || endDate == null || !endDate.isAfter(startDate)) {
                throw new BadRequestException("Provide both startDate and endDate with endDate strictly after startDate.");
            }
            return (int) ChronoUnit.DAYS.between(startDate, endDate);
        }
        return explicitDays != null ? explicitDays : 7;
    }
}
