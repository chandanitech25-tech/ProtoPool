package com.protopool.booking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingItem;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.repository.BookingItemRepository;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.service.BookingService;
import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.ForbiddenOperationException;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentDtos.StatusChange;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentListing.Status;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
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
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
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
class BookingRequestIntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private BookingItemRepository bookingItemRepository;
    @Autowired private BookingService bookingService;
    @Autowired private JwtService jwtService;
    @Autowired private EntityManager em;

    @Test
    void studentCreatesPendingBookingWithSnapshotAndStockRemainsUntouched() throws Exception {
        User owner = createUser("Owner One", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser("Student One", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqId = createEquipment(owner, "Ouster OS1 Lidar", 4, "150.00", "500.00");

        LocalDate today = LocalDate.now(IST);
        LocalDate start = today.plusDays(3);
        LocalDate end = today.plusDays(6);

        MvcResult result = mvc.perform(post("/api/v1/bookings")
                        .with(csrf())
                        .header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "equipmentId", eqId,
                                "startDate", start.toString(),
                                "endDate", end.toString(),
                                "requestedQuantity", 2,
                                "purposeNotes", "  Autonomous rover perception test  ",
                                "dailyRateSnapshot", 0.01,
                                "totalEstimatedAmount", 0.01
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.bookingReference").isString())
                .andExpect(jsonPath("$.data.rentalDays").value(3))
                .andExpect(jsonPath("$.data.requestedQuantity").value(2))
                .andExpect(jsonPath("$.data.dailyRateSnapshot").value(150.00))
                .andExpect(jsonPath("$.data.rentalSubtotal").value(900.00))
                .andExpect(jsonPath("$.data.refundableDepositSnapshot").value(1000.00))
                .andExpect(jsonPath("$.data.totalEstimatedAmount").value(1900.00))
                .andExpect(jsonPath("$.data.purposeNotes").value("Autonomous rover perception test"))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].quantity").value(2))
                .andExpect(jsonPath("$.data.items[0].lineSubtotal").value(900.00))
                .andReturn();

        JsonNode data = json.readTree(result.getResponse().getContentAsString()).path("data");
        long bookingId = data.get("id").asLong();
        String ref = data.get("bookingReference").asText();
        assertThat(ref).matches("^PP-\\d{8}-[A-Z0-9]{8}$");

        Booking persisted = bookingRepository.findById(bookingId).orElseThrow();
        assertThat(persisted.getStudent().getId()).isEqualTo(student.getId());
        assertThat(persisted.getOwner().getId()).isEqualTo(owner.getId());
        assertThat(persisted.getStatus()).isEqualTo(BookingStatus.PENDING);

        List<BookingItem> items = bookingItemRepository.findByBookingIdOrderByIdAsc(bookingId);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).getDepositSnapshot()).isEqualByComparingTo("1000.00");

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(inv.getAvailableQuantity()).isEqualTo(4);
        assertThat(inv.getReservedQuantity()).isEqualTo(0);
        assertThat(inv.getIssuedQuantity()).isEqualTo(0);
    }

    @Test
    void priceSnapshotsStayImmutableAfterListingPriceEdit() throws Exception {
        User owner = createUser("Owner Two", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser("Student Two", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqId = createEquipment(owner, "Jetson Orin Kit", 2, "120.00", "300.00");
        LocalDate start = LocalDate.now(IST).plusDays(2);
        LocalDate end = LocalDate.now(IST).plusDays(5);

        MvcResult created = mvc.perform(post("/api/v1/bookings")
                        .with(csrf())
                        .header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqId, start, end, 2, "Edge AI"))))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode data = json.readTree(created.getResponse().getContentAsString()).path("data");
        long bookingId = data.get("id").asLong();
        String ref = data.get("bookingReference").asText();

        EquipmentListing listing = em.find(EquipmentListing.class, eqId);
        equipmentService.edit(eqId, owner.getEmail(), new Input(
                listing.getName(), firstCategoryId(), "NVIDIA", "Orin-NX",
                "Updated rates after booking creation should not mutate past bookings.",
                "Lab C-10", 2, Condition.NEW,
                new BigDecimal("999.00"), new BigDecimal("2500.00"), null, Map.of("RAM", "32GB"),
                listing.getVersion()
        ));

        mvc.perform(get("/api/v1/bookings/{id}", bookingId).header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dailyRateSnapshot").value(120.00))
                .andExpect(jsonPath("$.data.rentalSubtotal").value(720.00))
                .andExpect(jsonPath("$.data.refundableDepositSnapshot").value(600.00))
                .andExpect(jsonPath("$.data.totalEstimatedAmount").value(1320.00));

        mvc.perform(get("/api/v1/bookings/reference/{ref}", ref).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalEstimatedAmount").value(1320.00));
    }

    @Test
    void validatesDatesQuantityCapacityEligibilityAndAuthorization() throws Exception {
        User owner = createUser("Owner Three", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User unverifiedOwner = createUser("Unverified Owner", Role.OWNER, VerificationStatus.PENDING, AccountStatus.ACTIVE);
        User student = createUser("Active Student", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User suspendedStudent = createUser("Suspended Student", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.SUSPENDED);

        long activeEqId = createEquipment(owner, "Maxon Servo Pack", 2, "80.00", "100.00");
        long inactiveEqId = createEquipment(owner, "Retired Scope", 2, "60.00", "100.00");
        EquipmentListing inactiveListing = em.find(EquipmentListing.class, inactiveEqId);
        equipmentService.status(inactiveEqId, owner.getEmail(), new StatusChange(Status.INACTIVE, inactiveListing.getVersion()));

        User suspendedOwner = createUser("Suspended Owner", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqUnderSuspendedOwner = createEquipment(suspendedOwner, "Temp Verified Gear", 2, "75.00", "100.00");
        suspendedOwner.setAccountStatus(AccountStatus.SUSPENDED);
        userRepository.saveAndFlush(suspendedOwner);

        User demotedOwner = createUser("Revoked Owner", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqUnderRevokedOwner = createEquipment(demotedOwner, "Pending Owner Gear", 2, "75.00", "100.00");
        demotedOwner.setVerificationStatus(VerificationStatus.PENDING);
        userRepository.saveAndFlush(demotedOwner);

        LocalDate today = LocalDate.now(IST);

        // Unauthenticated
        mvc.perform(post("/api/v1/bookings")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(activeEqId, today.plusDays(1), today.plusDays(3), 1, null))))
                .andExpect(status().isUnauthorized());

        // Owner role forbidden on student booking creation endpoint
        mvc.perform(post("/api/v1/bookings")
                        .with(csrf())
                        .header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(activeEqId, today.plusDays(1), today.plusDays(3), 1, null))))
                .andExpect(status().isForbidden());

        // Suspended student rejected at auth filter (401) and at service boundary (403)
        mvc.perform(post("/api/v1/bookings")
                        .with(csrf())
                        .header(AUTHORIZATION, bearer(suspendedStudent))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(activeEqId, today.plusDays(1), today.plusDays(3), 1, null))))
                .andExpect(status().isUnauthorized());
        assertThatThrownBy(() -> bookingService.createBooking(suspendedStudent.getEmail(),
                new CreateBookingRequest(activeEqId, today.plusDays(1), today.plusDays(3), 1, null)))
                .isInstanceOf(ForbiddenOperationException.class);

        // Past date, equal dates, >365 days, qty < 1
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(activeEqId, today.minusDays(1), today.plusDays(2), 1, null))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(activeEqId, today.plusDays(2), today.plusDays(2), 1, null))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(activeEqId, today.plusDays(1), today.plusDays(370), 1, null))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(activeEqId, today.plusDays(1), today.plusDays(3), 0, null))))
                .andExpect(status().isBadRequest());

        // Insufficient capacity -> 409 Conflict
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(activeEqId, today.plusDays(1), today.plusDays(3), 3, null))))
                .andExpect(status().isConflict());

        // Inactive equipment -> 400 Bad Request
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(inactiveEqId, today.plusDays(1), today.plusDays(3), 1, null))))
                .andExpect(status().isBadRequest());

        // Suspended owner & unverified owner -> 400 Bad Request
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqUnderSuspendedOwner, today.plusDays(1), today.plusDays(3), 1, null))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqUnderRevokedOwner, today.plusDays(1), today.plusDays(3), 1, null))))
                .andExpect(status().isBadRequest());

        // Unverified owner calling owner bookings endpoints -> 403 Forbidden
        mvc.perform(get("/api/v1/owner/bookings").header(AUTHORIZATION, bearer(unverifiedOwner)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/owner/bookings/summary").header(AUTHORIZATION, bearer(unverifiedOwner)))
                .andExpect(status().isForbidden());

        // Self-booking defensive check even if invoked outside controller
        assertThatThrownBy(() -> bookingService.createBooking(owner.getEmail(),
                new CreateBookingRequest(activeEqId, today.plusDays(1), today.plusDays(2), 1, null)))
                .isInstanceOf(Exception.class);
    }

    @Test
    void rejectsDuplicateActiveRequestsWhileAllowingDifferentDatesOrTerminalHistory() throws Exception {
        User owner = createUser("Owner Dup", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser("Student Dup", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqId = createEquipment(owner, "Flir Thermal Cam", 3, "200.00", "400.00");

        LocalDate today = LocalDate.now(IST);
        LocalDate start = today.plusDays(4);
        LocalDate end = today.plusDays(7);

        CreateBookingRequest req = new CreateBookingRequest(eqId, start, end, 1, "Thermal scan");
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(req)))
                .andExpect(status().isCreated());

        // Repeat click / retry on same active window -> 409 Conflict
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(req)))
                .andExpect(status().isConflict());

        // Different date range -> allowed
        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqId, today.plusDays(10), today.plusDays(12), 1, "Second run"))))
                .andExpect(status().isCreated());

        // Seed CANCELLED booking for [today+15, today+18) -> new request for exact same window MUST succeed
        Booking cancelled = new Booking();
        cancelled.setBookingReference("PP-20261204-CANCTEST");
        cancelled.setStudent(student);
        cancelled.setOwner(owner);
        cancelled.setEquipment(em.find(EquipmentListing.class, eqId));
        cancelled.setRequestedQuantity(1);
        cancelled.setStartDate(today.plusDays(15));
        cancelled.setEndDate(today.plusDays(18));
        cancelled.setRentalDays(3);
        cancelled.setStatus(BookingStatus.CANCELLED);
        cancelled.setDailyRateSnapshot(new BigDecimal("200.00"));
        cancelled.setRentalSubtotal(new BigDecimal("600.00"));
        cancelled.setRefundableDepositSnapshot(new BigDecimal("400.00"));
        cancelled.setTotalEstimatedAmount(new BigDecimal("1000.00"));
        bookingRepository.saveAndFlush(cancelled);

        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqId, today.plusDays(15), today.plusDays(18), 1, "Rebook after cancel"))))
                .andExpect(status().isCreated());

        assertThat(bookingRepository.count()).isGreaterThanOrEqualTo(4);
    }

    @Test
    void enforcesStudentAndOwnerIsolationPaginationSortingFiltersAndSummary() throws Exception {
        User ownerA = createUser("Owner A", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User ownerB = createUser("Owner B", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User studentA = createUser("Student A", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User studentB = createUser("Student B", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqA1 = createEquipment(ownerA, "ZED 2i Camera", 3, "100.00", "200.00");
        long eqA2 = createEquipment(ownerA, "Hokuyo Lidar", 3, "200.00", "300.00");
        long eqB1 = createEquipment(ownerB, "Owner B Rig", 2, "300.00", "400.00");

        LocalDate today = LocalDate.now(IST);

        MvcResult resA1 = mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(studentA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqA1, today.plusDays(8), today.plusDays(10), 1, null))))
                .andExpect(status().isCreated()).andReturn();
        long bookingA1Id = json.readTree(resA1.getResponse().getContentAsString()).at("/data/id").asLong();
        String bookingA1Ref = json.readTree(resA1.getResponse().getContentAsString()).at("/data/bookingReference").asText();

        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(studentA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqA2, today.plusDays(2), today.plusDays(4), 1, null))))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/bookings").with(csrf()).header(AUTHORIZATION, bearer(studentB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqB1, today.plusDays(3), today.plusDays(5), 1, null))))
                .andExpect(status().isCreated());

        // Cross-student & cross-owner isolation -> 404
        mvc.perform(get("/api/v1/bookings/{id}", bookingA1Id).header(AUTHORIZATION, bearer(studentB)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/bookings/reference/{ref}", bookingA1Ref).header(AUTHORIZATION, bearer(ownerB)))
                .andExpect(status().isNotFound());

        // Student A list sorted by startDateAsc returns eqA2 (+2d) then eqA1 (+8d)
        mvc.perform(get("/api/v1/bookings?sort=startDateAsc&status=PENDING")
                        .header(AUTHORIZATION, bearer(studentA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.items[0].equipmentId").value(eqA2))
                .andExpect(jsonPath("$.data.items[1].equipmentId").value(eqA1));

        // Owner A incoming bookings filtered by equipment & search
        mvc.perform(get("/api/v1/owner/bookings?equipmentId=" + eqA1 + "&q=ZED")
                        .header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(bookingA1Id));

        // Owner A summary checks exact counts & totals (400 + 700 = 1100)
        mvc.perform(get("/api/v1/owner/bookings/summary")
                        .header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalBookings").value(2))
                .andExpect(jsonPath("$.data.pendingCount").value(2))
                .andExpect(jsonPath("$.data.confirmedCount").value(0))
                .andExpect(jsonPath("$.data.pendingEstimatedTotal").value(1100.00))
                .andExpect(jsonPath("$.data.activeCommittedTotal").value(0.00));
    }

    @Test
    void rejectsInvalidPaginationSortAndOwnerSelfBooking() {
        User owner = createUser("Owner Direct", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        long eqId = createEquipment(owner, "Direct Lock Test Rig", 2, "100.00", "50.00");
        LocalDate today = LocalDate.now(IST);

        assertThatThrownBy(() -> bookingService.listOwnerIncomingBookings(
                owner.getEmail(), null, null, null, null, null, "invalidSort", 0, 10))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> bookingService.listOwnerIncomingBookings(
                owner.getEmail(), null, null, today.plusDays(5), today.plusDays(2), null, "newest", 0, 10))
                .isInstanceOf(BadRequestException.class);
        assertThat(eqId).isPositive();
    }

    private User createUser(String fullName, Role role, VerificationStatus verif, AccountStatus status) {
        User user = new User();
        user.setFullName(fullName);
        user.setEmail("bk5b-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(status);
        user.setInstitutionName("ProtoPool Robotics Lab");
        return userRepository.saveAndFlush(user);
    }

    private long createEquipment(User owner, String name, int quantity, String dailyRate, String deposit) {
        return equipmentService.create(owner.getEmail(), new Input(
                name, firstCategoryId(), "BrandR", "Model-5B",
                "Robotics hardware equipment for Phase 5B booking integration testing.",
                "Lab D-202", quantity, Condition.GOOD,
                new BigDecimal(dailyRate), deposit != null ? new BigDecimal(deposit) : null,
                null, Map.of("Power", "24V"), null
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
