package com.protopool.booking;

import com.protopool.auth.service.JwtService;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingItem;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistStatus;
import com.protopool.booking.repository.BookingItemRepository;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.WaitlistQueueRepository;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentDtos.StatusChange;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentListing.Status;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.InventoryDtos.AdjustStockRequest;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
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
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Transactional
class BookingFoundationIntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private InventoryService inventoryService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private BookingItemRepository bookingItemRepository;
    @Autowired private WaitlistQueueRepository waitlistRepository;
    @Autowired private JwtService jwtService;
    @Autowired private EntityManager em;

    @Test
    void availabilityExcludesDamagedMaintenanceAndPreventsDoubleCountingWithPhysicalStock() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Saleae Pro Logic", 5, "125.55", "250.25");

        // Move 1 unit -> DAMAGED and 1 unit -> MAINTENANCE => working capacity = 3
        inventoryService.adjustStock(eqId, owner.getEmail(),
                new AdjustStockRequest(InventoryStatus.AVAILABLE, InventoryStatus.DAMAGED, 1, null, "Bent pin", null));
        inventoryService.adjustStock(eqId, owner.getEmail(),
                new AdjustStockRequest(InventoryStatus.AVAILABLE, InventoryStatus.MAINTENANCE, 1, null, "USB port", null));

        // Simulate CONFIRMED future booking consuming 2 units on [today+5, today+8) AND pending/cancelled noise
        LocalDate today = LocalDate.now(IST);
        LocalDate slotStart = today.plusDays(5);
        LocalDate slotEnd = today.plusDays(8);

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        // Simulate physical inventory having reserved=2, available=1 (still total working = 3)
        // to prove working capacity (A + R + I = 3) prevents double-counting reserved units!
        inv.setAvailableQuantity(1);
        inv.setReservedQuantity(2);
        inventoryRepository.saveAndFlush(inv);

        persistBooking(owner, student, eqId, 2, slotStart, slotEnd, BookingStatus.CONFIRMED);
        persistBooking(owner, student, eqId, 3, slotStart, slotEnd, BookingStatus.PENDING);
        persistBooking(owner, student, eqId, 3, slotStart, slotEnd, BookingStatus.CANCELLED);

        // Overlapping dates [today+6, today+9): peak = 2, working = 3 => available = 1
        mvc.perform(get("/api/v1/equipment/" + eqId + "/availability")
                        .param("startDate", today.plusDays(6).toString())
                        .param("endDate", today.plusDays(9).toString())
                        .param("quantity", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workingCapacity").value(3))
                .andExpect(jsonPath("$.data.damagedQuantity").value(1))
                .andExpect(jsonPath("$.data.maintenanceQuantity").value(1))
                .andExpect(jsonPath("$.data.peakConcurrentReservedQuantity").value(2))
                .andExpect(jsonPath("$.data.availableQuantity").value(1))
                .andExpect(jsonPath("$.data.fulfillable").value(true));

        // Insufficient quantity (requesting 2 when only 1 available)
        mvc.perform(get("/api/v1/equipment/" + eqId + "/availability")
                        .param("startDate", today.plusDays(6).toString())
                        .param("endDate", today.plusDays(9).toString())
                        .param("quantity", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableQuantity").value(1))
                .andExpect(jsonPath("$.data.fulfillable").value(false));

        // Earlier non-overlapping window [today+1, today+5): back-to-back before slotStart => ALL 3 working units free!
        mvc.perform(get("/api/v1/equipment/" + eqId + "/availability")
                        .param("startDate", today.plusDays(1).toString())
                        .param("endDate", slotStart.toString())
                        .param("quantity", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.peakConcurrentReservedQuantity").value(0))
                .andExpect(jsonPath("$.data.availableQuantity").value(3))
                .andExpect(jsonPath("$.data.fulfillable").value(true));
    }

    @Test
    void overdueIssuedBookingConservativelyReducesFutureAvailability() throws Exception {
        User owner = createUser(Role.CLUB_ADMIN, VerificationStatus.VERIFIED);
        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Thermal Imager", 3, "200.00", null);

        EquipmentInventory inv = inventoryRepository.findById(eqId).orElseThrow();
        inv.setAvailableQuantity(1);
        inv.setIssuedQuantity(2);
        inventoryRepository.saveAndFlush(inv);

        LocalDate today = LocalDate.now(IST);
        // Overdue ISSUED booking (ended yesterday, still unreturned)
        persistBooking(owner, student, eqId, 2, today.minusDays(4), today.minusDays(1), BookingStatus.ISSUED);

        mvc.perform(get("/api/v1/equipment/" + eqId + "/availability")
                        .param("startDate", today.plusDays(2).toString())
                        .param("endDate", today.plusDays(5).toString())
                        .param("quantity", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workingCapacity").value(3))
                .andExpect(jsonPath("$.data.overdueIssuedQuantity").value(2))
                .andExpect(jsonPath("$.data.untrackedIssuedQuantity").value(0))
                .andExpect(jsonPath("$.data.availableQuantity").value(1))
                .andExpect(jsonPath("$.data.fulfillable").value(true));
    }

    @Test
    void rentalQuotationCalculatesAuthoritativeBigDecimalAmountsWithoutExposingPii() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Precision Servo Rig", 4, "125.55", "250.25");

        LocalDate today = LocalDate.now(IST);
        LocalDate start = today.plusDays(2);
        LocalDate end = today.plusDays(5); // 3 rental days

        // 3 days * 2 qty * 125.55 = 753.30; deposit 2 * 250.25 = 500.50; total = 1253.80
        String body = mvc.perform(get("/api/v1/equipment/" + eqId + "/quote")
                        .param("startDate", start.toString())
                        .param("endDate", end.toString())
                        .param("quantity", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rentalDays").value(3))
                .andExpect(jsonPath("$.data.quantity").value(2))
                .andExpect(jsonPath("$.data.dailyRate").value(125.55))
                .andExpect(jsonPath("$.data.rentalSubtotal").value(753.30))
                .andExpect(jsonPath("$.data.unitDeposit").value(250.25))
                .andExpect(jsonPath("$.data.refundableDeposit").value(500.50))
                .andExpect(jsonPath("$.data.totalEstimatedAmount").value(1253.80))
                .andExpect(jsonPath("$.data.currency").value("INR"))
                .andExpect(jsonPath("$.data.fulfillable").value(true))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(owner.getEmail());
        assertThat(body).doesNotContain("bookingReference");
    }

    @Test
    void invalidDatesQuantitiesAndInactiveListingVisibilityEnforced() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User stranger = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Lidar Sensor", 2, "100.00", null);
        LocalDate today = LocalDate.now(IST);

        // Past startDate
        mvc.perform(get("/api/v1/equipment/" + eqId + "/availability")
                        .param("startDate", today.minusDays(1).toString())
                        .param("endDate", today.plusDays(2).toString()))
                .andExpect(status().isBadRequest());

        // Zero-duration rental (start == end)
        mvc.perform(get("/api/v1/equipment/" + eqId + "/quote")
                        .param("startDate", today.plusDays(1).toString())
                        .param("endDate", today.plusDays(1).toString()))
                .andExpect(status().isBadRequest());

        // End before start
        mvc.perform(get("/api/v1/equipment/" + eqId + "/availability")
                        .param("startDate", today.plusDays(5).toString())
                        .param("endDate", today.plusDays(2).toString()))
                .andExpect(status().isBadRequest());

        // Zero quantity
        mvc.perform(get("/api/v1/equipment/" + eqId + "/quote")
                        .param("startDate", today.plusDays(1).toString())
                        .param("endDate", today.plusDays(3).toString())
                        .param("quantity", "0"))
                .andExpect(status().isBadRequest());

        // Deactivate listing -> stranger gets 404, owner gets 200
        equipmentService.status(eqId, owner.getEmail(), new StatusChange(Status.INACTIVE, 0L));

        mvc.perform(get("/api/v1/equipment/" + eqId + "/availability")
                        .header(AUTHORIZATION, bearer(stranger))
                        .param("startDate", today.plusDays(1).toString())
                        .param("endDate", today.plusDays(3).toString()))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/v1/equipment/" + eqId + "/quote")
                        .header(AUTHORIZATION, bearer(owner))
                        .param("startDate", today.plusDays(1).toString())
                        .param("endDate", today.plusDays(3).toString()))
                .andExpect(status().isOk());
    }

    @Test
    void waitlistQueuePersistsFifoOrderDeterministicallyWithTieBreaker() {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User studentA = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        User studentB = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Waitlist Drone", 1, "300.00", "500.00");
        EquipmentListing listing = em.find(EquipmentListing.class, eqId);

        Instant sharedTimestamp = Instant.now();
        WaitlistEntry first = new WaitlistEntry();
        first.setEquipment(listing);
        first.setStudent(studentA);
        first.setStartDate(LocalDate.now(IST).plusDays(3));
        first.setEndDate(LocalDate.now(IST).plusDays(5));
        first.setRequestedQuantity(1);
        first.setStatus(WaitlistStatus.WAITING);
        first.setJoinedAt(sharedTimestamp);
        waitlistRepository.saveAndFlush(first);

        WaitlistEntry second = new WaitlistEntry();
        second.setEquipment(listing);
        second.setStudent(studentB);
        second.setStartDate(LocalDate.now(IST).plusDays(3));
        second.setEndDate(LocalDate.now(IST).plusDays(6));
        second.setRequestedQuantity(1);
        second.setStatus(WaitlistStatus.WAITING);
        second.setJoinedAt(sharedTimestamp);
        waitlistRepository.saveAndFlush(second);

        var queue = waitlistRepository.findOverlappingWaitingFifo(
                eqId, LocalDate.now(IST).plusDays(2), LocalDate.now(IST).plusDays(7));
        assertThat(queue).hasSize(2);
        assertThat(queue.get(0).getId()).isEqualTo(first.getId());
        assertThat(queue.get(1).getId()).isEqualTo(second.getId());
    }

    private void persistBooking(
            User owner,
            User student,
            long equipmentId,
            int quantity,
            LocalDate startDate,
            LocalDate endDate,
            BookingStatus status
    ) {
        EquipmentListing eq = em.find(EquipmentListing.class, equipmentId);
        Booking b = new Booking();
        b.setBookingReference("PPB-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        b.setOwner(owner);
        b.setStudent(student);
        b.setEquipment(eq);
        b.setRequestedQuantity(quantity);
        b.setStartDate(startDate);
        b.setEndDate(endDate);
        b.setRentalDays((int) java.time.temporal.ChronoUnit.DAYS.between(startDate, endDate));
        b.setStatus(status);
        b.setDailyRateSnapshot(eq.getDailyRate());
        b.setRentalSubtotal(eq.getDailyRate().multiply(BigDecimal.valueOf((long) b.getRentalDays() * quantity)));
        b.setRefundableDepositSnapshot(BigDecimal.ZERO);
        b.setTotalEstimatedAmount(b.getRentalSubtotal());
        Booking saved = bookingRepository.saveAndFlush(b);

        BookingItem item = new BookingItem();
        item.setBooking(saved);
        item.setEquipment(eq);
        item.setQuantity(quantity);
        item.setDailyRateSnapshot(eq.getDailyRate());
        item.setDepositSnapshot(BigDecimal.ZERO);
        item.setLineSubtotal(b.getRentalSubtotal());
        bookingItemRepository.saveAndFlush(item);
    }

    private User createUser(Role role, VerificationStatus verif) {
        User user = new User();
        user.setFullName(role.name() + " Booking User");
        user.setEmail("bk-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(AccountStatus.ACTIVE);
        user.setInstitutionName("ProtoPool Booking Lab");
        return userRepository.saveAndFlush(user);
    }

    private long createEquipment(User owner, String name, int quantity, String dailyRate, String deposit) {
        return equipmentService.create(owner.getEmail(), new Input(
                name, firstCategoryId(), "BrandB", "Model-B",
                "Equipment listing for booking availability and quote tests.",
                "Lab B-101", quantity, Condition.GOOD,
                new BigDecimal(dailyRate), deposit != null ? new BigDecimal(deposit) : null,
                null, Map.of("Voltage", "5V"), null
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
