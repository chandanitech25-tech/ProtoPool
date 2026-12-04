package com.protopool.booking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.booking.dto.BookingDtos.ApproveBookingRequest;
import com.protopool.booking.dto.BookingDtos.CancelBookingRequest;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.dto.BookingDtos.RejectBookingRequest;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.service.BookingExpiryService;
import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.DuplicateResourceException;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentDtos.StatusChange;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentListing.Status;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.InventoryDtos.AdjustStockRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CreateMaintenanceRequest;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.service.InventoryService;
import com.protopool.inventory.service.MaintenanceService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Transactional
class BookingLifecycleIntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private InventoryService inventoryService;
    @Autowired private MaintenanceService maintenanceService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private BookingExpiryService expiryService;
    @Autowired private JwtService jwtService;
    @Autowired private EntityManager em;

    @Test
    void ownerApprovesBookingPreservesPricesAndKeepsPhysicalStockBucketsUnchanged() throws Exception {
        User owner = createUser("Owner Approve", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser("Student Approve", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqId = createEquipment(owner, "UR5e Cobot Arm", 3, "450.00", "1000.00");

        LocalDate today = LocalDate.now(IST);
        LocalDate start = today.plusDays(4);
        LocalDate end = today.plusDays(7);

        long bookingId = submitBooking(student, eqId, start, end, 2, "Pick-and-place trial");

        // Owner approves booking -> CONFIRMED, approvedAt populated, expiresAt cleared, physical AVAILABLE remains 3
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId)
                        .with(csrf())
                        .header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ApproveBookingRequest(0L, "Ready in bay 2"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.approvedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.expiresAt").doesNotExist())
                .andExpect(jsonPath("$.data.totalEstimatedAmount").value(4700.00));

        // Physical inventory must stay untouched for future confirmed reservation (AVAILABLE=3, RESERVED=0)
        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isEqualTo(3);
        assertThat(inv.getReservedQuantity()).isEqualTo(0);

        // Date availability for [start, end) drops to 1, while non-overlapping [end, end+2) retains full 3!
        mvc.perform(get("/api/v1/equipment/{id}/availability", eqId)
                        .param("startDate", start.toString())
                        .param("endDate", end.toString())
                        .param("quantity", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableQuantity").value(1))
                .andExpect(jsonPath("$.data.overlappingConfirmedCount").value(1));

        mvc.perform(get("/api/v1/equipment/{id}/availability", eqId)
                        .param("startDate", end.toString())
                        .param("endDate", end.plusDays(2).toString())
                        .param("quantity", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableQuantity").value(3))
                .andExpect(jsonPath("$.data.fulfillable").value(true));

        // Duplicate confirmation rejected with 409 Conflict
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId)
                        .with(csrf())
                        .header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isConflict());

        // Price snapshots survive subsequent listing price edit
        EquipmentListing listing = em.find(EquipmentListing.class, eqId);
        equipmentService.edit(eqId, owner.getEmail(), new Input(
                listing.getName(), firstCategoryId(), "Universal", "UR5e",
                "Updated daily rate after booking confirmation.",
                "Lab E-1", 3, Condition.NEW,
                new BigDecimal("999.00"), new BigDecimal("2500.00"), null, Map.of("Payload", "5kg"),
                listing.getVersion()
        ));

        mvc.perform(get("/api/v1/bookings/{id}", bookingId).header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dailyRateSnapshot").value(450.00))
                .andExpect(jsonPath("$.data.totalEstimatedAmount").value(4700.00));
    }

    @Test
    void enforcesAuthorizationCrossOwnerIsolationStaleVersionAndInvalidTransitions() throws Exception {
        User ownerA = createUser("Owner A", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User ownerB = createUser("Owner B", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User unverifiedOwner = createUser("Owner Pending", Role.OWNER, VerificationStatus.PENDING, AccountStatus.ACTIVE);
        User studentA = createUser("Student A", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User studentB = createUser("Student B", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqId = createEquipment(ownerA, "RealSense D455", 2, "90.00", "200.00");
        LocalDate start = LocalDate.now(IST).plusDays(5);
        LocalDate end = start.plusDays(3);
        long bookingId = submitBooking(studentA, eqId, start, end, 1, "Depth mapping");

        // Student/unverified/anonymous cannot approve -> 403/401
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId).with(csrf()))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(studentA)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(unverifiedOwner)))
                .andExpect(status().isForbidden());

        // Cross-owner & cross-student -> 404
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerB)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/owner/bookings/{id}/reject", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new RejectBookingRequest("Not yours", null))))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/bookings/{id}/cancel", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(studentB)))
                .andExpect(status().isNotFound());

        // Stale version rejected with 409 Conflict and rolled back cleanly (status remains PENDING)
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ApproveBookingRequest(99L, null))))
                .andExpect(status().isConflict());
        assertThat(bookingRepository.findById(bookingId).orElseThrow().getStatus()).isEqualTo(BookingStatus.PENDING);

        // Inactive equipment cannot confirm pending booking -> rolls back to PENDING cleanly
        EquipmentListing eq = em.find(EquipmentListing.class, eqId);
        equipmentService.status(eqId, ownerA.getEmail(), new StatusChange(Status.INACTIVE, eq.getVersion()));
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isBadRequest());
        assertThat(bookingRepository.findById(bookingId).orElseThrow().getStatus()).isEqualTo(BookingStatus.PENDING);

        // Reactivate & confirm -> cannot be rejected afterwards (invalid transition)
        eq = em.find(EquipmentListing.class, eqId);
        equipmentService.status(eqId, ownerA.getEmail(), new StatusChange(Status.ACTIVE, eq.getVersion()));
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/owner/bookings/{id}/reject", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new RejectBookingRequest("Too late to reject", null))))
                .andExpect(status().isBadRequest());

        // Cannot cancel ISSUED or RETURNED bookings
        long issuedId = submitBooking(studentB, eqId, start.plusDays(10), end.plusDays(10), 1, "Issued test");
        Booking issued = bookingRepository.findById(issuedId).orElseThrow();
        issued.setStatus(BookingStatus.ISSUED);
        issued.setIssuedAt(Instant.now());
        bookingRepository.saveAndFlush(issued);

        mvc.perform(post("/api/v1/bookings/{id}/cancel", issuedId)
                        .with(csrf()).header(AUTHORIZATION, bearer(studentB)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/owner/bookings/{id}/cancel", issuedId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CancelBookingRequest("Issued already", null))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectionRequiresMandatoryReasonAndStudentReadsReasonClearly() throws Exception {
        User owner = createUser("Owner Reject", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser("Student Reject", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqId = createEquipment(owner, "Saleae Logic Pro 16", 2, "100.00", "250.00");
        LocalDate start = LocalDate.now(IST).plusDays(3);
        long bookingId = submitBooking(student, eqId, start, start.plusDays(2), 1, "SPI capture");

        // Blank reason rejected with 400
        mvc.perform(post("/api/v1/owner/bookings/{id}/reject", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new RejectBookingRequest("  ", null))))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/owner/bookings/{id}/reject", bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new RejectBookingRequest("Calibration scheduled during this week", 0L))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"))
                .andExpect(jsonPath("$.data.cancellationReason").value("Calibration scheduled during this week"));

        mvc.perform(get("/api/v1/bookings/{id}", bookingId).header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"))
                .andExpect(jsonPath("$.data.cancellationReason").value("Calibration scheduled during this week"));

        // Physical inventory untouched
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isEqualTo(2);
    }

    @Test
    void cancellationReleasesCapacityOnceIsIdempotentAndEnforcesStartDateAndOwnerReasonRules() throws Exception {
        User owner = createUser("Owner Cancel", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s1 = createUser("Student One", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s2 = createUser("Student Two", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s3 = createUser("Student Three", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqId = createEquipment(owner, "Oscilloscope MSO5074", 2, "180.00", "400.00");
        LocalDate today = LocalDate.now(IST);
        LocalDate start = today.plusDays(6);
        LocalDate end = today.plusDays(9);

        long b1 = submitBooking(s1, eqId, start, end, 1, "Team 1");
        long b2 = submitBooking(s2, eqId, start, end, 1, "Team 2");
        long b3 = submitBooking(s3, eqId, start, end, 1, "Team 3");

        // Confirm b1 and b2 -> full 2/2 capacity used -> approving b3 fails with 409 Conflict
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", b1).with(csrf()).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", b2).with(csrf()).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", b3).with(csrf()).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isConflict());

        // Student s1 cancels confirmed booking before pickup -> releases 1 slot once & repeat cancel is idempotent (200)
        mvc.perform(post("/api/v1/bookings/{id}/cancel", b1).with(csrf()).header(AUTHORIZATION, bearer(s1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CancelBookingRequest("Lab plan shifted", null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));
        mvc.perform(post("/api/v1/bookings/{id}/cancel", b1).with(csrf()).header(AUTHORIZATION, bearer(s1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));

        // Now b3 approval succeeds cleanly!
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", b3).with(csrf()).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));

        // Owner cancellation requires non-blank reason
        mvc.perform(post("/api/v1/owner/bookings/{id}/cancel", b2).with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CancelBookingRequest("", null))))
                .andExpect(status().isBadRequest());

        // Active rental period already started: student cannot self-cancel CONFIRMED booking, owner CAN with reason
        Booking started = bookingRepository.findById(b2).orElseThrow();
        started.setStartDate(today);
        started.setEndDate(today.plusDays(2));
        bookingRepository.saveAndFlush(started);

        mvc.perform(post("/api/v1/bookings/{id}/cancel", b2).with(csrf()).header(AUTHORIZATION, bearer(s2)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/owner/bookings/{id}/cancel", b2).with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CancelBookingRequest("Student did not show up at lab desk", null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.cancellationReason").value("Cancelled by owner: Student did not show up at lab desk"));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void pendingExpiryExpiresOverdueRequestsDeterministicallyAndBlocksLateConfirmation() throws Exception {
        User owner = createUser("Owner Expiry", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s1 = createUser("Student Exp 1", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s2 = createUser("Student Exp 2", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqId = createEquipment(owner, "RPLidar S2", 2, "110.00", "300.00");
        LocalDate start = LocalDate.now(IST).plusDays(4);

        long overdueId = submitBooking(s1, eqId, start, start.plusDays(2), 1, "Will expire");
        long freshId = submitBooking(s2, eqId, start, start.plusDays(2), 1, "Still valid");

        // Set overdue booking expiresAt to 1 hour ago (committed immediately so REQUIRES_NEW expiry tx observes it)
        Booking overdue = bookingRepository.findById(overdueId).orElseThrow();
        overdue.setExpiresAt(Instant.now().minus(1, ChronoUnit.HOURS));
        bookingRepository.saveAndFlush(overdue);

        // Owner trying to confirm expired pending booking gets 409 Conflict immediately (even before scheduler runs!)
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", overdueId)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isConflict());

        // Deterministic expiry run transitions ONLY overdueId -> EXPIRED while freshId stays PENDING
        int expired = expiryService.expireDuePendingBookingsAt(Instant.now());
        assertThat(expired).isGreaterThanOrEqualTo(1);
        assertThat(bookingRepository.findById(overdueId).orElseThrow().getStatus()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(bookingRepository.findById(freshId).orElseThrow().getStatus()).isEqualTo(BookingStatus.PENDING);

        // Fresh booking can now be approved, and future expiry sweep does NOT expire CONFIRMED bookings
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", freshId)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));

        // Future expiry sweep does NOT expire CONFIRMED bookings
        assertThat(expiryService.expireSingleBooking(freshId, Instant.now().plus(10, ChronoUnit.DAYS))).isFalse();
        assertThat(bookingRepository.findById(freshId).orElseThrow().getStatus()).isEqualTo(BookingStatus.CONFIRMED);
    }

    @Test
    void stockRetirementBlockedBelowConfirmedDemandWhileSafetyDamageSurfacesConflictsExplicitly() throws Exception {
        User owner = createUser("Owner Safety", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser("Student Safety", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqId = createEquipment(owner, "Jetson AGX Orin", 2, "300.00", "800.00");
        LocalDate start = LocalDate.now(IST).plusDays(7);

        long bId = submitBooking(student, eqId, start, start.plusDays(3), 2, "Vision pipeline");
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", bId).with(csrf()).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());

        // Avoidable retirement (AVAILABLE -> RETIRED) below confirmed demand (2) -> blocked 409 Conflict
        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThatThrownBy(() -> inventoryService.adjustStock(
                eqId,
                owner.getEmail(),
                new AdjustStockRequest(InventoryStatus.AVAILABLE, InventoryStatus.RETIRED, 1, null, "Retiring healthy unit", inv.getVersion())
        )).isInstanceOf(DuplicateResourceException.class);

        // Voluntary listing shrink via edit() below confirmed demand -> blocked 409 Conflict
        EquipmentListing listing = em.find(EquipmentListing.class, eqId);
        assertThatThrownBy(() -> equipmentService.edit(eqId, owner.getEmail(), new Input(
                listing.getName(), firstCategoryId(), "NVIDIA", "AGX",
                "Attempt to shrink capacity below confirmed reservations.",
                "Lab F-1", 1, Condition.GOOD,
                new BigDecimal("300.00"), new BigDecimal("800.00"), null, null, listing.getVersion()
        ))).isInstanceOf(DuplicateResourceException.class);

        // Genuine safety damage / maintenance MUST NOT be blocked and MUST NOT silently cancel booking
        maintenanceService.createMaintenanceRequest(owner.getEmail(), new CreateMaintenanceRequest(
                eqId, null, 1, InventoryStatus.AVAILABLE, "Power rail short circuit safety check", Condition.FAIR, "Urgent", null));

        // Confirmed booking remains CONFIRMED (never silently cancelled!) and conflict is explicitly surfaced!
        assertThat(bookingRepository.findById(bId).orElseThrow().getStatus()).isEqualTo(BookingStatus.CONFIRMED);

        mvc.perform(get("/api/v1/owner/bookings/summary").header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirmedCount").value(1))
                .andExpect(jsonPath("$.data.capacityConflictCount").value(1));

        mvc.perform(get("/api/v1/owner/bookings/conflicts").header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].bookingId").value(bId))
                .andExpect(jsonPath("$.data[0].workingCapacity").value(1))
                .andExpect(jsonPath("$.data[0].peakCommittedQuantity").value(2))
                .andExpect(jsonPath("$.data[0].shortfallQuantity").value(1));

        mvc.perform(get("/api/v1/bookings/{id}", bId).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.capacityConflict").value(true))
                .andExpect(jsonPath("$.data.capacityShortfall").value(1));

        mvc.perform(get("/api/v1/owner/bookings/conflict-report").header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirmedShortfallCount").value(1))
                .andExpect(jsonPath("$.data.alerts[0].severity").value("CONFIRMED_SHORTFALL"))
                .andExpect(jsonPath("$.data.alerts[0].shortfallQuantity").value(1))
                .andExpect(jsonPath("$.data.alerts[0].causes[0]").value("UNDER_MAINTENANCE"));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation = Propagation.NOT_SUPPORTED)
    void ownerCalendarReturnsCrossBoundaryBookingsAndEnforcesAuthorizationAndConflictReportSeparatesPendingFromConfirmed() throws Exception {
        User ownerA = createUser("Owner Cal A", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User ownerB = createUser("Owner Cal B", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s1 = createUser("Student Cal 1", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s2 = createUser("Student Cal 2", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqA = createEquipment(ownerA, "Jetson AGX Orin", 1, "400.00", "1000.00");
        long eqB = createEquipment(ownerB, "Owner B Scanner", 1, "200.00", "500.00");

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        LocalDate start1 = today.plusDays(2);
        LocalDate end1 = today.plusDays(12);
        long confirmedBooking = submitBooking(s1, eqA, start1, end1, 1, "Calibration sprint");
        long overlappingPending = submitBooking(s2, eqA, today.plusDays(4), today.plusDays(8), 1, "Competing request");

        // Owner approves booking 1 -> booking 2 becomes PENDING_CAPACITY_BLOCK in conflict-report
        mvc.perform(post("/api/v1/owner/bookings/{id}/approve", confirmedBooking)
                        .with(csrf())
                        .header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/owner/bookings/conflict-report").header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirmedShortfallCount").value(0))
                .andExpect(jsonPath("$.data.pendingBlockedCount").value(1))
                .andExpect(jsonPath("$.data.alerts[0].bookingId").value(overlappingPending))
                .andExpect(jsonPath("$.data.alerts[0].severity").value("PENDING_CAPACITY_BLOCK"));

        // Calendar query over [today+5, today+10) MUST include booking starting earlier at today+2 (start < to && end > from)
        mvc.perform(get("/api/v1/owner/bookings/calendar")
                        .param("from", today.plusDays(5).toString())
                        .param("to", today.plusDays(10).toString())
                        .header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.timezone").value("Asia/Kolkata"))
                .andExpect(jsonPath("$.data.bookings.length()").value(2))
                .andExpect(jsonPath("$.data.equipmentCapacities[0].equipmentId").value(eqA))
                .andExpect(jsonPath("$.data.equipmentCapacities[0].workingCapacity").value(1));

        // Cross-owner equipmentId & student role guards
        mvc.perform(get("/api/v1/owner/bookings/calendar")
                        .param("equipmentId", String.valueOf(eqB))
                        .header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/v1/owner/bookings/calendar")
                        .header(AUTHORIZATION, bearer(s1)))
                .andExpect(status().isForbidden());

        // Range guard (> 62 days rejected with 400)
        mvc.perform(get("/api/v1/owner/bookings/calendar")
                        .param("from", today.toString())
                        .param("to", today.plusDays(90).toString())
                        .header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isBadRequest());
    }

    private long submitBooking(User student, long eqId, LocalDate start, LocalDate end, int qty, String notes) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/bookings")
                        .with(csrf())
                        .header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqId, start, end, qty, notes))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode root = json.readTree(res.getResponse().getContentAsString());
        return root.at("/data/id").asLong();
    }

    private User createUser(String fullName, Role role, VerificationStatus verif, AccountStatus status) {
        User user = new User();
        user.setFullName(fullName);
        user.setEmail("bk5c-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(status);
        user.setInstitutionName("ProtoPool Robotics Lab");
        return userRepository.saveAndFlush(user);
    }

    private long createEquipment(User owner, String name, int quantity, String dailyRate, String deposit) {
        return equipmentService.create(owner.getEmail(), new Input(
                name, firstCategoryId(), "Brand5C", "Model-5C",
                "Equipment listing for Phase 5C booking lifecycle integration tests.",
                "Lab E-101", quantity, Condition.GOOD,
                new BigDecimal(dailyRate), new BigDecimal(deposit),
                null, Map.of("Voltage", "24V"), null
        )).id();
    }

    private long firstCategoryId() {
        return em.createQuery("SELECT c FROM EquipmentCategory c ORDER BY c.id", EquipmentCategory.class)
                .setMaxResults(1)
                .getSingleResult()
                .getId();
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }
}
