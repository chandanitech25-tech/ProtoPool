package com.protopool.engineering;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.booking.dto.BookingDtos.ApproveBookingRequest;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.dto.HandoverDtos.IssueBookingRequest;
import com.protopool.booking.service.BookingHandoverService;
import com.protopool.engineering.dto.EngineeringDtos.AdHocComponentSpec;
import com.protopool.engineering.dto.EngineeringDtos.BudgetOptimizeRequest;
import com.protopool.engineering.dto.EngineeringDtos.CoaSpecUpsertRequest;
import com.protopool.engineering.dto.EngineeringDtos.CompatibilityCheckRequest;
import com.protopool.engineering.dto.EngineeringDtos.OptimizerSlotInput;
import com.protopool.engineering.dto.EngineeringDtos.ProjectGenerateRequest;
import com.protopool.engineering.dto.EngineeringDtos.ProjectPlanItemInput;
import com.protopool.engineering.dto.EngineeringDtos.SaveProjectPlanRequest;
import com.protopool.engineering.model.CompatibilityStatus;
import com.protopool.engineering.model.OptimizerMode;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.InventoryDtos.RegisterAssetRequest;
import com.protopool.inventory.model.InventoryStatus;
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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "protopool.booking.expiry-scheduler-enabled=false",
        "protopool.waitlist.scheduler-enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class EngineeringAndAnalyticsIntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private InventoryService inventoryService;
    @Autowired private BookingHandoverService handoverService;
    @Autowired private JwtService jwtService;
    @Autowired private EntityManager em;

    @Test
    void smartProjectBuilderGeneratesBomReadsCoaAndEnforcesStudentOwnership() throws Exception {
        User owner = createUser("Builder Owner", Role.OWNER, VerificationStatus.VERIFIED);
        User otherOwner = createUser("Other Owner", Role.OWNER, VerificationStatus.VERIFIED);
        User studentA = createUser("Builder Student A", Role.STUDENT, VerificationStatus.VERIFIED);
        User studentB = createUser("Builder Student B", Role.STUDENT, VerificationStatus.VERIFIED);

        Long mcuCat = categoryId("Microcontrollers");
        Long sensorCat = categoryId("Sensors");

        long arduinoId = createEquipment(owner, mcuCat, "Arduino Uno R3 Bench Unit", "40.00", "250.00", 4);
        long sensorId = createEquipment(owner, sensorCat, "HC-SR04 Ultrasonic Sensor Pack", "15.00", "100.00", 5);

        // Unauthorized owner rejected when setting COA specs on another owner's equipment
        mvc.perform(put("/api/v1/owner/equipment/{id}/coa-specs", arduinoId)
                        .with(csrf()).header(AUTHORIZATION, bearer(otherOwner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CoaSpecUpsertRequest(
                                "ARDUINO_AVR", new BigDecimal("5.00"), null, null, new BigDecimal("5.00"),
                                50, 400, "UART,I2C,SPI,PWM", 0, 14, "USB_5V", "NONE", null, null,
                                "HEADER_PINS", new BigDecimal("950.00"), "Maker Store", "Uno 5V")))
                )
                .andExpect(status().isNotFound());

        // True owner upserts COA specs cleanly
        mvc.perform(put("/api/v1/owner/equipment/{id}/coa-specs", arduinoId)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CoaSpecUpsertRequest(
                                "ARDUINO_AVR", new BigDecimal("5.00"), new BigDecimal("7.00"), new BigDecimal("12.00"),
                                new BigDecimal("5.00"), 50, 400, "UART,I2C,SPI,PWM,GPIO", 0, 14, "USB_5V", "NONE",
                                null, null, "HEADER_PINS", new BigDecimal("950.00"), "Catalog ref", "5V MCU")))
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.controllerFamily").value("ARDUINO_AVR"))
                .andExpect(jsonPath("$.data.referencePurchasePriceInr").value(950.00));

        // Generate BOM from AUTONOMOUS_ROVER template
        MvcResult genRes = mvc.perform(post("/api/v1/projects/generate")
                        .with(csrf()).header(AUTHORIZATION, bearer(studentA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ProjectGenerateRequest(
                                "AUTONOMOUS_ROVER", "Rover Prototype X", null, "Campus line test",
                                new BigDecimal("1500.00"), 5, null, null, false, null
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bomItems").isArray())
                .andReturn();
        JsonNode genData = json.readTree(genRes.getResponse().getContentAsString()).at("/data");
        assertThat(genData.at("/costComparison/itemsWithPurchaseReferenceCount").asInt()).isEqualTo(1);
        assertThat(genData.at("/costComparison/sourcedPurchaseTotalInr").asDouble()).isEqualTo(950.00);

        // Save student plan & verify cross-student isolation
        MvcResult saveRes = mvc.perform(post("/api/v1/projects")
                        .with(csrf()).header(AUTHORIZATION, bearer(studentA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new SaveProjectPlanRequest(
                                "Rover Plan v1", "AUTONOMOUS_ROVER", "Autonomous Robotics", "Notes",
                                new BigDecimal("1500.00"), 5, null, null, OptimizerMode.MANUAL, CompatibilityStatus.COMPATIBLE,
                                List.of(
                                        new ProjectPlanItemInput("Main Controller", arduinoId, null, 1, true, null, "Core"),
                                        new ProjectPlanItemInput("Distance Sensor", sensorId, null, 1, true, new BigDecimal("200.00"), "User ref")
                                )
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.estimatedRentalSubtotal").value(275.00))
                .andExpect(jsonPath("$.data.estimatedPurchaseTotal").value(1150.00))
                .andReturn();
        long planId = json.readTree(saveRes.getResponse().getContentAsString()).at("/data/id").asLong();

        mvc.perform(get("/api/v1/projects/{id}", planId).header(AUTHORIZATION, bearer(studentB)))
                .andExpect(status().isNotFound());

        mvc.perform(delete("/api/v1/projects/{id}", planId).with(csrf()).header(AUTHORIZATION, bearer(studentA)))
                .andExpect(status().isOk());
    }

    @Test
    void budgetOptimizerDpBeatsGreedyOnKnapsackCounterexampleAndChecksDateAvailability() throws Exception {
        User owner = createUser("Opt Owner", Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser("Opt Student", Role.STUDENT, VerificationStatus.VERIFIED);
        Long mcuCat = categoryId("Microcontrollers");

        // Classic 0-1 Knapsack counterexample over 1-day rental budget = ₹100:
        // Item A: ₹60/day (priority 60 => ratio 1.0)
        // Item B: ₹50/day (priority 48 => ratio 0.96)
        // Item C: ₹50/day (priority 48 => ratio 0.96)
        // Greedy picks A (60), leaving ₹40 -> utility = 60.
        // DP picks B + C (cost 100) -> utility = 96 > 60!
        long itemA = createEquipment(owner, mcuCat, "Opt Unit Alpha", "60.00", "0.00", 2);
        long itemB = createEquipment(owner, mcuCat, "Opt Unit Beta", "50.00", "0.00", 2);
        long itemC = createEquipment(owner, mcuCat, "Opt Unit Gamma", "50.00", "0.00", 2);
        // Unavailable on dates item D (all units confirmed)
        long itemBusy = createEquipment(owner, mcuCat, "Opt Unit Busy", "10.00", "0.00", 1);

        LocalDate s = LocalDate.now(IST).plusDays(20);
        LocalDate e = s.plusDays(1);
        long bBusy = createAndApproveBooking(owner, student, itemBusy, s, e, 1);
        assertThat(bBusy).isPositive();

        BudgetOptimizeRequest req = new BudgetOptimizeRequest(
                new BigDecimal("100.00"),
                1,
                null,
                null,
                false,
                List.of(
                        new OptimizerSlotInput("Slot A", null, null, 1, false, 60, List.of(itemA)),
                        new OptimizerSlotInput("Slot B", null, null, 1, false, 48, List.of(itemB)),
                        new OptimizerSlotInput("Slot C", null, null, 1, false, 48, List.of(itemC))
                )
        );

        MvcResult optRes = mvc.perform(post("/api/v1/projects/optimize")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode data = json.readTree(optRes.getResponse().getContentAsString()).at("/data");
        assertThat(data.at("/dpOptimalResult/totalUtilityScore").asInt()).isEqualTo(96);
        assertThat(data.at("/greedyHeuristicResult/totalUtilityScore").asInt()).isEqualTo(60);
        assertThat(data.at("/dpUtilityAdvantageOverGreedy").asInt()).isEqualTo(36);
        assertThat(data.at("/infeasibleRequiredBudget").asBoolean()).isFalse();

        // When dates overlap itemBusy's confirmed booking, live date availability excludes itemBusy cleanly!
        BudgetOptimizeRequest datedReq = new BudgetOptimizeRequest(
                new BigDecimal("100.00"),
                null,
                s,
                e,
                false,
                List.of(new OptimizerSlotInput("Slot Busy", null, null, 1, true, 90, List.of(itemBusy)))
        );
        mvc.perform(post("/api/v1/projects/optimize")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(datedReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.infeasibleRequiredBudget").value(true))
                .andExpect(jsonPath("$.data.dpOptimalResult.slotsCoveredCount").value(0));
    }

    @Test
    void compatibilityCheckerFlagsLogicMismatchMissingAdcGpioExhaustionAndMissingSpecsHonestly() throws Exception {
        User owner = createUser("Compat Owner", Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser("Compat Student", Role.STUDENT, VerificationStatus.VERIFIED);
        Long sensorCat = categoryId("Sensors");

        // Listing with ZERO COA metadata -> MUST report INSUFFICIENT_INFO honestly, never guess!
        long unspecId = createEquipment(owner, sensorCat, "Mystery Custom Lidar", "50.00", "200.00", 1);

        mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(unspecId), List.of(), false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INSUFFICIENT_INFO"))
                .andExpect(jsonPath("$.data.componentAudits[0].missingFields").isNotEmpty());

        // Raspberry Pi (3.3V, no ANALOG) + Analog Soil Sensor (5V, ANALOG) -> INCOMPATIBLE
        AdHocComponentSpec rpi = new AdHocComponentSpec(
                "Raspberry Pi 4B", "RASPBERRY_PI", new BigDecimal("5.00"),
                new BigDecimal("4.75"), new BigDecimal("5.25"), new BigDecimal("3.30"),
                600, 1200, List.of("I2C", "SPI", "UART", "GPIO"), 0, 26,
                "USB_C", null, null, null, "HEADER_PINS"
        );
        AdHocComponentSpec analogSensor = new AdHocComponentSpec(
                "Analog Moisture Probe", "PERIPHERAL", new BigDecimal("5.00"),
                new BigDecimal("4.50"), new BigDecimal("5.50"), new BigDecimal("5.00"),
                15, null, List.of("ANALOG"), 1, 0,
                "BUS_POWERED", null, null, null, "HEADER_PINS"
        );

        MvcResult badRes = mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(), List.of(rpi, analogSensor), false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INCOMPATIBLE"))
                .andReturn();
        String badStr = badRes.getResponse().getContentAsString();
        assertThat(badStr).contains("LOGIC_LEVEL_MISMATCH").contains("INTERFACE_BUS_MISMATCH");

        // Arduino Uno (5V, ANALOG) + matching 5V Ultrasonic Sensor -> COMPATIBLE
        AdHocComponentSpec uno = new AdHocComponentSpec(
                "Arduino Uno R3", "ARDUINO_AVR", new BigDecimal("5.00"),
                new BigDecimal("7.00"), new BigDecimal("12.00"), new BigDecimal("5.00"),
                50, 400, List.of("UART", "I2C", "SPI", "PWM", "ANALOG", "GPIO"), 0, 14,
                "USB_5V", null, null, null, "HEADER_PINS"
        );
        AdHocComponentSpec hcsr04 = new AdHocComponentSpec(
                "HC-SR04 Sensor", "PERIPHERAL", new BigDecimal("5.00"),
                new BigDecimal("4.50"), new BigDecimal("5.50"), new BigDecimal("5.00"),
                15, null, List.of("GPIO", "PWM"), 2, 0,
                "BUS_POWERED", null, null, null, "HEADER_PINS"
        );

        mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(), List.of(uno, hcsr04), false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPATIBLE"))
                .andExpect(jsonPath("$.data.totalGpioRequired").value(2))
                .andExpect(jsonPath("$.data.totalGpioAvailable").value(14));
    }

    @Test
    void ownerTrackingAndAnalyticsReportCsvAndSparseForecastHonesty() throws Exception {
        User owner = createUser("Track Owner", Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser("Track Student", Role.STUDENT, VerificationStatus.VERIFIED);
        Long mcuCat = categoryId("Microcontrollers");

        long eqId = createEquipment(owner, mcuCat, "=CMD_INJECT_Rig", "120.00", "400.00", 1);
        var asset = inventoryService.registerAsset(eqId, owner.getEmail(),
                new RegisterAssetRequest("TRK-ASSET-01", "SN-TRK-01", Condition.GOOD,
                        "Tracked serialized unit", true, InventoryStatus.AVAILABLE, "Init asset"));

        LocalDate today = LocalDate.now(IST);
        long bId = createAndApproveBooking(owner, student, eqId, today, today.plusDays(3), 1);
        MvcResult tokRes = mvc.perform(post("/api/v1/bookings/{id}/pickup-token", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isOk())
                .andReturn();
        String pickupToken = json.readTree(tokRes.getResponse().getContentAsString()).at("/data/token").asText();
        mvc.perform(post("/api/v1/owner/bookings/{id}/issue", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new IssueBookingRequest(pickupToken, List.of(asset.id()), "Issued for tracking test", null))))
                .andExpect(status().isOk());

        // Unified Tracking workspace reflects live custody + timeline
        mvc.perform(get("/api/v1/owner/tracking/workspace").header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kpis.issuedUnits").value(1))
                .andExpect(jsonPath("$.data.activeCustodyHolds[0].assignedAssetCodes[0]").value("TRK-ASSET-01"))
                .andExpect(jsonPath("$.data.assets[0].assetCode").value("TRK-ASSET-01"));

        mvc.perform(get("/api/v1/owner/tracking/assets/{id}", asset.id()).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignments[0].studentName").value("Track Student"));

        // Analytics report computes estimated revenue honestly and flags INSUFFICIENT_DATA on 1 booking
        mvc.perform(get("/api/v1/owner/analytics/report").header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.estimatedRentalRevenueInr").value(360.00))
                .andExpect(jsonPath("$.data.summary.refundableDepositsHeldInr").value(400.00))
                .andExpect(jsonPath("$.data.summary.verifiedStudentSavingsInr").isEmpty())
                .andExpect(jsonPath("$.data.forecast.forecastAvailable").value(false))
                .andExpect(jsonPath("$.data.forecast.status").value("INSUFFICIENT_DATA"));

        // CSV Export escapes leading '=' formula cell cleanly
        MvcResult csvAsync = mvc.perform(get("/api/v1/owner/analytics/export").header(AUTHORIZATION, bearer(owner)))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult csvRes = mvc.perform(asyncDispatch(csvAsync))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("text/csv")))
                .andReturn();
        assertThat(csvRes.getResponse().getContentAsString()).contains("'=CMD_INJECT_Rig");
    }

    @Test
    void budgetOptimizerAndBuilderRespectFutureDatesOnIssuedStockAndLargeBudgets() throws Exception {
        User owner = createUser("Future Owner", Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser("Future Student", Role.STUDENT, VerificationStatus.VERIFIED);
        Long mcuCat = categoryId("Microcontrollers");

        long eqId = createEquipment(owner, mcuCat, "Arduino Future Uno R3", "75.00", "250.00", 1);
        var asset = inventoryService.registerAsset(eqId, owner.getEmail(),
                new RegisterAssetRequest("FUT-ASSET-01", "SN-FUT-01", Condition.GOOD,
                        "Issued today, free next week", true, InventoryStatus.AVAILABLE, "Init future asset"));

        LocalDate today = LocalDate.now(IST);
        long bId = createAndApproveBooking(owner, student, eqId, today, today.plusDays(3), 1);
        MvcResult tokRes = mvc.perform(post("/api/v1/bookings/{id}/pickup-token", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isOk())
                .andReturn();
        String pickupToken = json.readTree(tokRes.getResponse().getContentAsString()).at("/data/token").asText();
        mvc.perform(post("/api/v1/owner/bookings/{id}/issue", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new IssueBookingRequest(pickupToken, List.of(asset.id()), "Checked out now", null))))
                .andExpect(status().isOk());

        LocalDate futureStart = today.plusDays(10);
        LocalDate futureEnd = today.plusDays(12);

        // Large budget (> Integer.MAX_VALUE) must not overflow, and currently-issued stock must remain selectable for free future dates.
        BudgetOptimizeRequest largeFutureReq = new BudgetOptimizeRequest(
                new BigDecimal("3000000000.00"),
                null,
                futureStart,
                futureEnd,
                false,
                List.of(new OptimizerSlotInput("Primary Controller", "Microcontrollers", "Arduino", 1, true, 90, List.of(eqId)))
        );
        mvc.perform(post("/api/v1/projects/optimize")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(largeFutureReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.infeasibleRequiredBudget").value(false))
                .andExpect(jsonPath("$.data.dpOptimalResult.slotsCoveredCount").value(1));

        // Smart Project Builder must likewise include the unit for future dates rather than filtering it on current stock == 0.
        MvcResult genRes = mvc.perform(post("/api/v1/projects/generate")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ProjectGenerateRequest(
                                "AUTONOMOUS_ROVER", "Future Rover", null, "Next-week lab test",
                                new BigDecimal("5000.00"), null, futureStart, futureEnd, false, null))))
                .andExpect(status().isOk())
                .andReturn();
        String genBody = genRes.getResponse().getContentAsString();
        assertThat(genBody).contains("Arduino Future Uno R3");
    }

    @Test
    void budgetOptimizerBlocksMismatchedJumperWiresSeparatesCostsAndSplitsMissingSlots() throws Exception {
        User owner = createUser("Opt Guard Owner", Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser("Opt Guard Student", Role.STUDENT, VerificationStatus.VERIFIED);

        Long mcuCat = categoryId("Microcontrollers");
        Long sensorCat = categoryId("Sensors");
        Long protoCat = categoryId("Prototyping Tools");
        Long labCat = categoryId("Laboratory Equipment");

        // Cheap passive wire kit whose description says "for microcontroller rigs" MUST NOT match Main Controller!
        equipmentService.create(owner.getEmail(), new Input(
                "120-Piece Dupont Jumper Wire Kit", protoCat, "ProtoBench", "JW-120-MF",
                "Color-coded ribbon jumper wires for microcontroller rigs and sensors.",
                "ECE Makerspace", 15, Condition.NEW,
                new BigDecimal("10.00"), new BigDecimal("60.00"), null, Map.of(), null
        ));
        // Rate ₹45/day preserves isolation from the ₹40/day Arduino Uno used by smartProjectBuilderGeneratesBomReadsCoaAndEnforcesStudentOwnership
        createEquipment(owner, mcuCat, "Arduino UNO R3 Starter Board", "45.00", "250.00", 5);
        createEquipment(owner, sensorCat, "HC-SR04 Ultrasonic Sensor Pack", "15.00", "100.00", 8);
        createEquipment(owner, labCat, "100 MHz Digital Oscilloscope", "260.00", "2200.00", 2);

        List<OptimizerSlotInput> slots = List.of(
                new OptimizerSlotInput("Main Controller", "Microcontrollers", "arduino esp32", 1, true, 100, null),
                new OptimizerSlotInput("Distance Sensor", "Sensors", "ultrasonic sensor", 1, true, 85, null),
                new OptimizerSlotInput("Diagnostic Instrument", "Laboratory Equipment", "oscilloscope", 1, false, 55, null)
        );

        // 1. Rental-only budget ₹500 for 5 days: both DP & Greedy pick Arduino UNO (₹225) + HC-SR04 (₹75) = ₹300 rent, never Jumper Wires!
        MvcResult rentalOnlyRes = mvc.perform(post("/api/v1/projects/optimize")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new BudgetOptimizeRequest(
                                new BigDecimal("500.00"), 5, null, null, false, slots
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dpOptimalResult.totalRentalCostInr").value(300.00))
                .andExpect(jsonPath("$.data.dpOptimalResult.totalDepositCostInr").value(350.00))
                .andExpect(jsonPath("$.data.dpOptimalResult.totalUpfrontCostInr").value(650.00))
                .andExpect(jsonPath("$.data.dpOptimalResult.totalBudgetUsedInr").value(300.00))
                .andExpect(jsonPath("$.data.dpOptimalResult.remainingBudgetInr").value(200.00))
                .andExpect(jsonPath("$.data.greedyHeuristicResult.totalRentalCostInr").value(300.00))
                .andExpect(jsonPath("$.data.greedyHeuristicResult.totalDepositCostInr").value(350.00))
                .andExpect(jsonPath("$.data.greedyHeuristicResult.totalUpfrontCostInr").value(650.00))
                .andExpect(jsonPath("$.data.greedyHeuristicResult.remainingBudgetInr").value(200.00))
                .andExpect(jsonPath("$.data.dpOptimalResult.missingRequiredSlots").isEmpty())
                .andExpect(jsonPath("$.data.dpOptimalResult.missingOptionalSlots[0]").value("Diagnostic Instrument"))
                .andExpect(jsonPath("$.data.greedyHeuristicResult.missingRequiredSlots").isEmpty())
                .andExpect(jsonPath("$.data.greedyHeuristicResult.missingOptionalSlots[0]").value("Diagnostic Instrument"))
                .andReturn();
        String body1 = rentalOnlyRes.getResponse().getContentAsString();
        assertThat(body1).doesNotContain("Dupont Jumper Wire Kit");
        assertThat(body1).contains("Arduino UNO R3 Starter Board");

        // 2. Include deposits inside ₹650 budget, even with preferredCategory = null and keyword = "arduino controller": still blocks Jumper Wire Kit!
        List<OptimizerSlotInput> uncategorizedSlots = List.of(
                new OptimizerSlotInput("Main Controller", null, "arduino controller", 1, true, 100, null),
                new OptimizerSlotInput("Distance Sensor", null, "ultrasonic", 1, true, 85, null),
                new OptimizerSlotInput("Diagnostic Instrument", null, "oscilloscope", 1, false, 55, null)
        );
        MvcResult withDepRes = mvc.perform(post("/api/v1/projects/optimize")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new BudgetOptimizeRequest(
                                new BigDecimal("650.00"), 5, null, null, true, uncategorizedSlots
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dpOptimalResult.totalBudgetUsedInr").value(650.00))
                .andExpect(jsonPath("$.data.dpOptimalResult.remainingBudgetInr").value(0.00))
                .andExpect(jsonPath("$.data.dpOptimalResult.totalUpfrontCostInr").value(650.00))
                .andExpect(jsonPath("$.data.greedyHeuristicResult.totalBudgetUsedInr").value(650.00))
                .andReturn();
        assertThat(withDepRes.getResponse().getContentAsString()).doesNotContain("Dupont Jumper Wire Kit");

        // 3. Low budget ₹100 separates missingRequiredSlots ("Main Controller") from missingOptionalSlots ("Diagnostic Instrument")
        mvc.perform(post("/api/v1/projects/optimize")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new BudgetOptimizeRequest(
                                new BigDecimal("100.00"), 5, null, null, false, slots
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.infeasibleRequiredBudget").value(true))
                .andExpect(jsonPath("$.data.dpOptimalResult.missingRequiredSlots[0]").value("Main Controller"))
                .andExpect(jsonPath("$.data.dpOptimalResult.missingOptionalSlots[0]").value("Diagnostic Instrument"))
                .andExpect(jsonPath("$.data.greedyHeuristicResult.missingRequiredSlots[0]").value("Main Controller"))
                .andExpect(jsonPath("$.data.greedyHeuristicResult.missingOptionalSlots[0]").value("Diagnostic Instrument"));
    }

    @Test
    void smartProjectBuilderHandlesMultiSlotRequiredOptionalMatchingDatesAndSaveRetrieval() throws Exception {
        User owner = createUser("BOM Matrix Owner", Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser("BOM Matrix Student", Role.STUDENT, VerificationStatus.VERIFIED);

        Long mcuCat = categoryId("Microcontrollers");
        Long sensorCat = categoryId("Sensors");
        Long motorCat = categoryId("Motors and Motor Drivers");
        Long powerCat = categoryId("Power Supply and Batteries");

        long unoId = createEquipment(owner, mcuCat, "Arduino UNO Matrix Board", "50.00", "250.00", 3);
        long sensorId = createEquipment(owner, sensorCat, "HC-SR04 Matrix Sensor", "15.00", "100.00", 4);
        long l298Id = createEquipment(owner, motorCat, "L298N Dual H-Bridge Matrix Driver", "25.00", "180.00", 3);
        long psuId = createEquipment(owner, powerCat, "Battery & LiPo Power Supply Matrix", "85.00", "700.00", 2);

        // Book PSU completely during [today+20, today+23] to test date-specific unavailability on BOM generation
        LocalDate busyStart = LocalDate.now(IST).plusDays(20);
        LocalDate busyEnd = busyStart.plusDays(3);
        createAndApproveBooking(owner, student, psuId, busyStart, busyEnd, 2);

        // 1. All 4 slots of AUTONOMOUS_ROVER appear even when Power Supply is booked on selected dates
        MvcResult partialRes = mvc.perform(post("/api/v1/projects/generate")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ProjectGenerateRequest(
                                "AUTONOMOUS_ROVER", "Matrix Rover Dated", null, "Test complete vs partial BOM",
                                new BigDecimal("2000.00"), null, busyStart, busyEnd, false, null
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bomItems.length()").value(4))
                .andReturn();
        JsonNode partialJson = json.readTree(partialRes.getResponse().getContentAsString()).at("/data");
        assertThat(partialJson.at("/bomItems/0/recommendedMatch/equipmentName").asText()).isNotBlank();
        assertThat(partialJson.at("/bomItems/1/recommendedMatch/equipmentName").asText()).isNotBlank();
        assertThat(partialJson.at("/bomItems/2/recommendedMatch/equipmentId").asLong()).isEqualTo(l298Id);
        // Verify Power Supply slot reflects unavailable on busy dates
        JsonNode powerSlot = partialJson.at("/bomItems/3");
        assertThat(powerSlot.at("/slotName").asText()).isEqualTo("Power Supply / Battery");
        assertThat(powerSlot.at("/recommendedMatch/dateAvailable").asBoolean()).isFalse();

        // 2. Custom multi-slot request including both Matched Required + Unmatched Optional slots -> saves & retrieves cleanly
        MvcResult customGenRes = mvc.perform(post("/api/v1/projects/generate")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ProjectGenerateRequest(
                                "CUSTOM_PROJECT", "Custom Rover Plan", "Robotics", "Multi-slot test",
                                new BigDecimal("2500.00"), 4, null, null, false,
                                List.of(
                                        new com.protopool.engineering.dto.EngineeringDtos.CustomBomRequirement(
                                                "Main Controller", "Microcontrollers", "arduino", 1, true, 100, null),
                                        new com.protopool.engineering.dto.EngineeringDtos.CustomBomRequirement(
                                                "Distance Sensor", "Sensors", "ultrasonic", 2, true, 90, null),
                                        new com.protopool.engineering.dto.EngineeringDtos.CustomBomRequirement(
                                                "Motor Driver", "Motors and Motor Drivers", "l298n", 1, true, 85, null),
                                        new com.protopool.engineering.dto.EngineeringDtos.CustomBomRequirement(
                                                "Thermal Imager", "Sensors", "flir thermal camera", 1, false, 40, null)
                                )
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bomItems.length()").value(4))
                .andExpect(jsonPath("$.data.bomItems[3].unmetSlot").value(true))
                .andReturn();
        JsonNode customData = json.readTree(customGenRes.getResponse().getContentAsString()).at("/data");
        assertThat(customData.at("/costComparison/totalMatchedItemsCount").asInt()).isEqualTo(3);

        // Save plan and verify saved retrieval includes all 4 items
        MvcResult savedRes = mvc.perform(post("/api/v1/projects")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new SaveProjectPlanRequest(
                                "Saved Matrix Build", "CUSTOM_PROJECT", "Robotics", "Persisted check",
                                new BigDecimal("2500.00"), 4, null, null, OptimizerMode.MANUAL, CompatibilityStatus.INSUFFICIENT_INFO,
                                List.of(
                                        new ProjectPlanItemInput("Main Controller", unoId, null, 1, true, null, "Controller"),
                                        new ProjectPlanItemInput("Distance Sensor", sensorId, null, 2, true, null, "Sensors"),
                                        new ProjectPlanItemInput("Motor Driver", l298Id, null, 1, true, null, "H-bridge"),
                                        new ProjectPlanItemInput("Thermal Imager", null, "Custom Thermal Camera", 1, false, null, "Optional custom")
                                )
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.items.length()").value(4))
                .andReturn();
        long savedPlanId = json.readTree(savedRes.getResponse().getContentAsString()).at("/data/id").asLong();

        mvc.perform(get("/api/v1/projects/{id}", savedPlanId).header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Saved Matrix Build"))
                .andExpect(jsonPath("$.data.items.length()").value(4));
    }

    @Test
    void coaCompatibilityMatrixCoversArduinoAnalogRpiAnalogShifterAndMotorDriverLimits() throws Exception {
        User student = createUser("COA Matrix Student", Role.STUDENT, VerificationStatus.VERIFIED);

        AdHocComponentSpec arduino = new AdHocComponentSpec(
                "Arduino Uno R3", "ARDUINO_AVR", new BigDecimal("5.00"),
                new BigDecimal("7.00"), new BigDecimal("12.00"), new BigDecimal("5.00"),
                50, 400, List.of("UART", "I2C", "SPI", "PWM", "ANALOG", "GPIO"), 0, 14,
                "USB_5V", null, null, null, "HEADER_PINS"
        );
        AdHocComponentSpec analog5V = new AdHocComponentSpec(
                "5V Analog Soil Probe", "PERIPHERAL", new BigDecimal("5.00"),
                new BigDecimal("4.50"), new BigDecimal("5.50"), new BigDecimal("5.00"),
                15, null, List.of("ANALOG"), 1, 0,
                "BUS_POWERED", null, null, null, "HEADER_PINS"
        );
        AdHocComponentSpec rpi4 = new AdHocComponentSpec(
                "Raspberry Pi 4B", "RASPBERRY_PI", new BigDecimal("5.00"),
                new BigDecimal("4.75"), new BigDecimal("5.25"), new BigDecimal("3.30"),
                600, 1200, List.of("I2C", "SPI", "UART", "PWM", "GPIO"), 0, 26,
                "USB_C", null, null, null, "HEADER_PINS"
        );
        AdHocComponentSpec digital5VSensor = new AdHocComponentSpec(
                "HC-SR04 5V Sensor", "PERIPHERAL", new BigDecimal("5.00"),
                new BigDecimal("4.50"), new BigDecimal("5.50"), new BigDecimal("5.00"),
                15, null, List.of("GPIO", "PWM"), 2, 0,
                "BUS_POWERED", null, null, null, "HEADER_PINS"
        );
        AdHocComponentSpec mg996rServo = new AdHocComponentSpec(
                "MG996R PWM Servo", "ACTUATOR", new BigDecimal("5.00"),
                new BigDecimal("4.80"), new BigDecimal("7.20"), new BigDecimal("5.00"),
                200, null, List.of("PWM", "GPIO"), 1, 0,
                "DC_6V", "SERVO", null, null, "HEADER_PINS"
        );
        AdHocComponentSpec heavyDcMotor = new AdHocComponentSpec(
                "3A Industrial DC Motor", "ACTUATOR", new BigDecimal("12.00"),
                new BigDecimal("6.00"), new BigDecimal("12.00"), new BigDecimal("5.00"),
                3000, null, List.of("PWM", "GPIO"), 2, 0,
                "LIPO_3S", "DC", null, null, "TERMINAL_BLOCK"
        );
        AdHocComponentSpec l298nDriver = new AdHocComponentSpec(
                "L298N Dual H-Bridge Driver", "DRIVER", new BigDecimal("5.00"),
                new BigDecimal("5.00"), new BigDecimal("35.00"), new BigDecimal("5.00"),
                40, null, List.of("PWM", "GPIO"), 4, 0,
                "LIPO_3S", "DC", new BigDecimal("35.00"), new BigDecimal("2.00"), "TERMINAL_BLOCK"
        );

        // 1. Arduino + 5V Analog Sensor -> COMPATIBLE
        mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(), List.of(arduino, analog5V), false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPATIBLE"));

        // 2. Raspberry Pi 4 + 5V Analog Sensor -> INCOMPATIBLE (Logic mismatch + Missing ADC)
        String rpiAnalogRes = mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(), List.of(rpi4, analog5V), false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INCOMPATIBLE"))
                .andReturn().getResponse().getContentAsString();
        assertThat(rpiAnalogRes).contains("LOGIC_LEVEL_MISMATCH").contains("INTERFACE_BUS_MISMATCH");

        // 3. Raspberry Pi 4 + 5V Digital PWM/GPIO Sensor WITHOUT shifter -> INCOMPATIBLE; WITH levelShifterIncluded=true -> COMPATIBLE
        mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(), List.of(rpi4, digital5VSensor), false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INCOMPATIBLE"));

        mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(), List.of(rpi4, digital5VSensor), true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPATIBLE"));

        // 4. Arduino + PWM Servo -> COMPATIBLE with external power rail advisory; Arduino + bare DC motor -> INCOMPATIBLE
        String servoRes = mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(), List.of(arduino, mg996rServo), false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPATIBLE"))
                .andReturn().getResponse().getContentAsString();
        assertThat(servoRes).contains("SERVO_EXTERNAL_POWER_RECOMMENDED");

        String bareDcRes = mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(), List.of(arduino, heavyDcMotor), false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INCOMPATIBLE"))
                .andReturn().getResponse().getContentAsString();
        assertThat(bareDcRes).contains("MISSING_MOTOR_DRIVER");

        // 5. L298N (2A limit) + 3A DC motor -> INCOMPATIBLE (DRIVER_CURRENT_EXCEEDED)
        String overCurrentRes = mvc.perform(post("/api/v1/projects/compatibility-check")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CompatibilityCheckRequest(
                                List.of(), List.of(arduino, l298nDriver, heavyDcMotor), false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INCOMPATIBLE"))
                .andReturn().getResponse().getContentAsString();
        assertThat(overCurrentRes).contains("DRIVER_CURRENT_EXCEEDED");
    }

    private long createAndApproveBooking(User owner, User student, long eqId, LocalDate s, LocalDate e, int qty) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/bookings")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqId, s, e, qty, "Test booking"))))
                .andExpect(status().isCreated())
                .andReturn();
        long id = json.readTree(res.getResponse().getContentAsString()).at("/data/id").asLong();
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", id)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ApproveBookingRequest(null, "Approved"))))
                .andExpect(status().isOk());
        return id;
    }

    private User createUser(String name, Role role, VerificationStatus verif) {
        User u = new User();
        u.setFullName(name);
        u.setEmail("eng-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        u.setPasswordHash("hashed");
        u.setRole(role);
        u.setVerificationStatus(verif);
        u.setAccountStatus(AccountStatus.ACTIVE);
        u.setInstitutionName("ProtoPool Engineering Lab");
        return userRepository.saveAndFlush(u);
    }

    private long createEquipment(User owner, long catId, String name, String rate, String deposit, int qty) {
        return equipmentService.create(owner.getEmail(), new Input(
                name, catId, "ProtoBrand", "Model-6",
                "Equipment created for automated engineering suite integration test.",
                "Lab Annex 1", qty, Condition.GOOD,
                new BigDecimal(rate), new BigDecimal(deposit),
                null, Map.of(), null
        )).id();
    }

    private long categoryId(String name) {
        var cats = equipmentService.categories();
        return cats.stream()
                .filter(c -> c.name().equalsIgnoreCase(name))
                .findFirst()
                .orElse(cats.get(0))
                .id();
    }

    private String bearer(User u) {
        return "Bearer " + jwtService.generateToken(u);
    }
}
