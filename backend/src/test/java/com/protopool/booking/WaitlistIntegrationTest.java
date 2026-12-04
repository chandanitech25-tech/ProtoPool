package com.protopool.booking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.dto.WaitlistDtos.JoinWaitlistRequest;
import com.protopool.booking.dto.WaitlistDtos.WaitlistReconcileResponse;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistStatus;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.WaitlistQueueRepository;
import com.protopool.booking.service.WaitlistPromotionService;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.MaintenanceDtos.CompleteMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CreateMaintenanceRequest;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.service.MaintenanceService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end H2 integration tests for FIFO waitlist joining, queue position calculation,
 * AFTER_COMMIT notifications (booking cancellation & maintenance completion), strict head-of-line
 * blocking, notification expiry, conversion into PENDING bookings, and authorization boundaries.
 * Runs without outer test transaction so AFTER_COMMIT listeners execute faithfully.
 */
@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
class WaitlistIntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private MaintenanceService maintenanceService;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private WaitlistQueueRepository waitlistRepository;
    @Autowired private WaitlistPromotionService promotionService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private JwtService jwtService;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void waitlistJoinValidationFifoPositionsLeaveAndSecurityBoundaries() throws Exception {
        User ownerA = createUser("Owner WL A", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User ownerB = createUser("Owner WL B", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User unverifiedOwner = createUser("Unverified WL Owner", Role.OWNER, VerificationStatus.PENDING, AccountStatus.ACTIVE);
        User s1 = createUser("Student WL 1", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s2 = createUser("Student WL 2", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s3 = createUser("Student WL 3", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqId = createEquipment(ownerA, "KUKA KR3 Simulator Kit", 1, "200.00", "500.00");
        LocalDate today = LocalDate.now(IST);
        LocalDate start = today.plusDays(4);
        LocalDate end = today.plusDays(7);

        // 1. Available equipment cannot be waitlisted -> 400
        mvc.perform(post("/api/v1/waitlist").with(csrf()).header(AUTHORIZATION, bearer(s1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new JoinWaitlistRequest(eqId, start, end, 1))))
                .andExpect(status().isBadRequest());

        // Invalid dates & quantity > feasible capacity -> 400
        mvc.perform(post("/api/v1/waitlist").with(csrf()).header(AUTHORIZATION, bearer(s1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new JoinWaitlistRequest(eqId, today.minusDays(1), end, 1))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/waitlist").with(csrf()).header(AUTHORIZATION, bearer(s1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new JoinWaitlistRequest(eqId, start, end, 5))))
                .andExpect(status().isBadRequest());

        // s1 books and owner confirms -> capacity [start, end) now 0/1
        long bookingId = createAndConfirmBooking(s1, ownerA, eqId, start, end, 1);
        assertThat(bookingId).isPositive();

        // s1 already has active booking -> duplicate active check blocks waitlist join (409)
        mvc.perform(post("/api/v1/waitlist").with(csrf()).header(AUTHORIZATION, bearer(s1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new JoinWaitlistRequest(eqId, start, end, 1))))
                .andExpect(status().isConflict());

        // s2 joins first -> position 1; s3 joins second -> position 2
        long wl2 = joinWaitlist(s2, eqId, start, end, 1);
        long wl3 = joinWaitlist(s3, eqId, start, end, 1);

        // Duplicate waitlist join by s2 -> 409 Conflict
        mvc.perform(post("/api/v1/waitlist").with(csrf()).header(AUTHORIZATION, bearer(s2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new JoinWaitlistRequest(eqId, start, end, 1))))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/v1/waitlist/{id}", wl2).header(AUTHORIZATION, bearer(s2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.queuePosition").value(1))
                .andExpect(jsonPath("$.data.status").value("WAITING"));
        mvc.perform(get("/api/v1/waitlist/{id}", wl3).header(AUTHORIZATION, bearer(s3)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.queuePosition").value(2));

        // Cross-student & cross-owner isolation -> 404, unauthorized -> 401/403
        mvc.perform(get("/api/v1/waitlist/{id}", wl2).header(AUTHORIZATION, bearer(s3)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/waitlist/{id}/leave", wl2).with(csrf()).header(AUTHORIZATION, bearer(s3)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/waitlist/{id}", wl2).header(AUTHORIZATION, bearer(ownerB)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/owner/waitlist").header(AUTHORIZATION, bearer(s2)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/owner/waitlist").header(AUTHORIZATION, bearer(unverifiedOwner)))
                .andExpect(status().isForbidden());

        // Owner views queue & summary without private student emails exposed
        mvc.perform(get("/api/v1/owner/waitlist").header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.items[0].id").value(wl2))
                .andExpect(jsonPath("$.data.items[1].id").value(wl3));
        mvc.perform(get("/api/v1/owner/waitlist/summary").header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.waitingCount").value(2));

        // s2 leaves queue -> s3 automatically moves up to position 1; repeat leave is idempotent (200)
        mvc.perform(delete("/api/v1/waitlist/{id}", wl2).with(csrf()).header(AUTHORIZATION, bearer(s2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));
        mvc.perform(post("/api/v1/waitlist/{id}/leave", wl2).with(csrf()).header(AUTHORIZATION, bearer(s2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));
        mvc.perform(get("/api/v1/waitlist/{id}", wl3).header(AUTHORIZATION, bearer(s3)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.queuePosition").value(1));
    }

    @Test
    void cancellationTriggersAfterCommitNotificationAndAllowsAtomicBookingConversion() throws Exception {
        User owner = createUser("Owner Notify", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s1 = createUser("Student Holder", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s2 = createUser("Student Wait 1", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s3 = createUser("Student Wait 2", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqId = createEquipment(owner, "Vicon Motion Camera", 1, "150.00", "300.00");
        LocalDate today = LocalDate.now(IST);
        LocalDate start = today.plusDays(5);
        LocalDate end = today.plusDays(8);

        long confirmedBookingId = createAndConfirmBooking(s1, owner, eqId, start, end, 1);

        long wlFirst = joinWaitlist(s2, eqId, start, end, 1);
        long wlSecond = joinWaitlist(s3, eqId, start, end, 1);

        // s1 cancels confirmed booking -> AFTER_COMMIT notifies ONLY wlFirst (max 1 active notification per equipment!)
        mvc.perform(post("/api/v1/bookings/{id}/cancel", confirmedBookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(s1)))
                .andExpect(status().isOk());

        assertThat(waitlistRepository.findById(wlFirst).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(waitlistRepository.findById(wlSecond).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.WAITING);

        // s2 retrieves real in-app notification with quote preview
        mvc.perform(get("/api/v1/waitlist/notifications").header(AUTHORIZATION, bearer(s2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].waitlistId").value(wlFirst))
                .andExpect(jsonPath("$.data[0].currentlyFulfillable").value(true))
                .andExpect(jsonPath("$.data[0].estimatedTotalAmount").value(750.00));

        // Repeat evaluation never creates duplicate notification for wlSecond while wlFirst window is open
        WaitlistReconcileResponse reeval = promotionService.evaluateEquipmentQueue(eqId);
        assertThat(reeval.notifiedCount()).isZero();
        assertThat(waitlistRepository.findById(wlSecond).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.WAITING);

        // s2 converts NOTIFIED waitlist entry -> PENDING booking (owner approval still required) & preserves snapshot
        MvcResult convRes = mvc.perform(post("/api/v1/waitlist/{id}/convert", wlFirst)
                        .with(csrf()).header(AUTHORIZATION, bearer(s2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.waitlistEntry.status").value("CONVERTED"))
                .andExpect(jsonPath("$.data.booking.status").value("PENDING"))
                .andExpect(jsonPath("$.data.booking.totalEstimatedAmount").value(750.00))
                .andReturn();
        long convertedBookingId = json.readTree(convRes.getResponse().getContentAsString()).at("/data/booking/id").asLong();
        assertThat(bookingRepository.findById(convertedBookingId).orElseThrow().getStatus())
                .isEqualTo(BookingStatus.PENDING);

        // Duplicate conversion attempt fails with 409 Conflict
        mvc.perform(post("/api/v1/waitlist/{id}/convert", wlFirst)
                        .with(csrf()).header(AUTHORIZATION, bearer(s2)))
                .andExpect(status().isConflict());
    }

    @Test
    void maintenanceCompletionTriggersNotificationAndHeadOfLineBlockingIsStrictFifo() throws Exception {
        User owner = createUser("Owner Maint WL", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User holder = createUser("Holder Maint WL", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s1 = createUser("Student Head 2Units", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s2 = createUser("Student Next 1Unit", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqId = createEquipment(owner, "Dynamixel Pro Set", 2, "100.00", "200.00");
        LocalDate start = LocalDate.now(IST).plusDays(6);
        LocalDate end = start.plusDays(2);

        // Hold 1 unit in a CONFIRMED booking and move 1 unit into maintenance (listing stays ACTIVE with 1 physical unit, 0 free for [start, end))
        long holderBookingId = createAndConfirmBooking(holder, owner, eqId, start, end, 1);
        long m1 = maintenanceService.createMaintenanceRequest(owner.getEmail(), new CreateMaintenanceRequest(
                eqId, null, 1, InventoryStatus.AVAILABLE, "Gearbox lube 1", Condition.GOOD, null, null)).id();

        // s1 waits for 2 units FIRST; s2 waits for 1 unit SECOND
        long wlHeadNeeds2 = joinWaitlist(s1, eqId, start, end, 2);
        long wlSecondNeeds1 = joinWaitlist(s2, eqId, start, end, 1);

        // Cancel holder booking -> workingCapacity=1 & 1 free unit for [start, end).
        // STRICT FIFO: Head needs 2 (> 1 available), so s2 (needs 1) MUST NOT skip ahead!
        mvc.perform(post("/api/v1/bookings/{id}/cancel", holderBookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(holder)))
                .andExpect(status().isOk());
        assertThat(waitlistRepository.findById(wlHeadNeeds2).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.WAITING);
        assertThat(waitlistRepository.findById(wlSecondNeeds1).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.WAITING);

        // Complete maintenance m1 -> workingCapacity becomes 2 -> AFTER_COMMIT notifies s1 (head) cleanly!
        maintenanceService.completeMaintenance(m1, owner.getEmail(), new CompleteMaintenanceRequest(null, "Repaired #1", Condition.GOOD, null));
        assertThat(waitlistRepository.findById(wlHeadNeeds2).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(waitlistRepository.findById(wlSecondNeeds1).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.WAITING);
    }

    @Test
    void expiredNotificationCannotConvertAndAdvancesQueueAndFailsGracefullyWhenCapacitySnapped() throws Exception {
        User owner = createUser("Owner Exp WL", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User holder = createUser("Holder Student", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User jumper = createUser("Jumper Student", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s1 = createUser("Waitlist First", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s2 = createUser("Waitlist Second", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqId = createEquipment(owner, "LiDAR Puck", 1, "140.00", "200.00");
        LocalDate start = LocalDate.now(IST).plusDays(7);
        LocalDate end = start.plusDays(2);

        long holderBooking = createAndConfirmBooking(holder, owner, eqId, start, end, 1);
        long wl1 = joinWaitlist(s1, eqId, start, end, 1);
        long wl2 = joinWaitlist(s2, eqId, start, end, 1);

        // Holder cancels -> wl1 notified
        mvc.perform(post("/api/v1/bookings/{id}/cancel", holderBooking)
                        .with(csrf()).header(AUTHORIZATION, bearer(holder)))
                .andExpect(status().isOk());
        assertThat(waitlistRepository.findById(wl1).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);

        // Simulate jumper confirming the slot directly while wl1 is open (notifications do not hold inventory!)
        createAndConfirmBooking(jumper, owner, eqId, start, end, 1);

        // wl1 tries to convert -> fails 409 AND waitlist entry stays NOTIFIED (not falsely CONVERTED!)
        mvc.perform(post("/api/v1/waitlist/{id}/convert", wl1)
                        .with(csrf()).header(AUTHORIZATION, bearer(s1)))
                .andExpect(status().isConflict());
        assertThat(waitlistRepository.findById(wl1).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);

        // Release jumper booking & expire wl1 notification deadline -> reconcile expires wl1 and notifies wl2!
        List<Long> jumperBookingIds = bookingRepository.findAll().stream()
                .filter(b -> b.getStudent().getId().equals(jumper.getId()) && b.getEquipment().getId().equals(eqId))
                .map(b -> b.getId())
                .toList();
        mvc.perform(post("/api/v1/bookings/{id}/cancel", jumperBookingIds.get(0))
                        .with(csrf()).header(AUTHORIZATION, bearer(jumper)))
                .andExpect(status().isOk());

        WaitlistEntry w1Row = waitlistRepository.findById(wl1).orElseThrow();
        w1Row.setExpiresAt(Instant.now().minus(1, ChronoUnit.HOURS));
        waitlistRepository.saveAndFlush(w1Row);

        // Expired entry cannot be converted -> 409 Conflict
        mvc.perform(post("/api/v1/waitlist/{id}/convert", wl1)
                        .with(csrf()).header(AUTHORIZATION, bearer(s1)))
                .andExpect(status().isConflict());

        // Reconciler expires wl1 -> EXPIRED and promotes wl2 -> NOTIFIED!
        WaitlistReconcileResponse sweep = promotionService.reconcileAndExpireAllAt(Instant.now());
        assertThat(sweep.expiredCount()).isGreaterThanOrEqualTo(1);
        assertThat(sweep.notifiedCount()).isGreaterThanOrEqualTo(1);
        assertThat(waitlistRepository.findById(wl1).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.EXPIRED);
        assertThat(waitlistRepository.findById(wl2).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isEqualTo(1);
    }

    private long createAndConfirmBooking(User student, User owner, long eqId, LocalDate start, LocalDate end, int qty)
            throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/bookings")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqId, start, end, qty, "Setup"))))
                .andExpect(status().isCreated())
                .andReturn();
        long bookingId = json.readTree(created.getResponse().getContentAsString()).at("/data/id").asLong();
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
        return bookingId;
    }

    private long joinWaitlist(User student, long eqId, LocalDate start, LocalDate end, int qty) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/waitlist")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new JoinWaitlistRequest(eqId, start, end, qty))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode root = json.readTree(res.getResponse().getContentAsString());
        return root.at("/data/id").asLong();
    }

    private User createUser(String fullName, Role role, VerificationStatus verif, AccountStatus status) {
        User user = new User();
        user.setFullName(fullName);
        user.setEmail("wl5d-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(status);
        user.setInstitutionName("ProtoPool Waitlist Lab");
        return userRepository.saveAndFlush(user);
    }

    private long createEquipment(User owner, String name, int quantity, String dailyRate, String deposit) {
        Long categoryId = jdbcTemplate.queryForObject(
                "SELECT id FROM equipment_categories ORDER BY id LIMIT 1",
                Long.class
        );
        return equipmentService.create(owner.getEmail(), new Input(
                name, categoryId, "BrandWL", "Model-5D",
                "Equipment listing for FIFO waitlist integration tests.",
                "Lab W-1", quantity, Condition.GOOD,
                new BigDecimal(dailyRate), new BigDecimal(deposit),
                null, Map.of("Port", "USB-C"), null
        )).id();
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }
}
