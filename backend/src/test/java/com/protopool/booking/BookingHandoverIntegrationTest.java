package com.protopool.booking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.protopool.auth.service.JwtService;
import com.protopool.booking.dto.BookingDtos.ApproveBookingRequest;
import com.protopool.booking.dto.BookingDtos.CancelBookingRequest;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.dto.HandoverDtos.AssetReturnDecisionRequest;
import com.protopool.booking.dto.HandoverDtos.IssueBookingRequest;
import com.protopool.booking.dto.HandoverDtos.ReturnBookingRequest;
import com.protopool.booking.dto.HandoverDtos.VerifyHandoverTokenRequest;
import com.protopool.booking.dto.WaitlistDtos.JoinWaitlistRequest;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingHandoverToken;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.model.HandoverTokenPurpose;
import com.protopool.booking.model.HandoverTokenStatus;
import com.protopool.booking.model.ReturnCondition;
import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistStatus;
import com.protopool.booking.repository.BookingHandoverTokenRepository;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.BookingReturnInspectionRepository;
import com.protopool.booking.repository.WaitlistQueueRepository;
import com.protopool.booking.service.BookingHandoverService;
import com.protopool.booking.service.QrCodeService;
import com.protopool.equipment.EquipmentCategory;
import com.protopool.equipment.EquipmentDtos.Input;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.dto.InventoryDtos.RegisterAssetRequest;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.MaintenanceStatus;
import com.protopool.inventory.model.TrackingMode;
import com.protopool.inventory.repository.EquipmentAssetRepository;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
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

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "protopool.booking.expiry-scheduler-enabled=false",
        "protopool.waitlist.scheduler-enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class BookingHandoverIntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private InventoryService inventoryService;
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private EquipmentAssetRepository assetRepository;
    @Autowired private MaintenanceRecordRepository maintenanceRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private BookingHandoverTokenRepository tokenRepository;
    @Autowired private BookingReturnInspectionRepository inspectionRepository;
    @Autowired private WaitlistQueueRepository waitlistRepository;
    @Autowired private BookingHandoverService handoverService;
    @Autowired private QrCodeService qrCodeService;
    @Autowired private JwtService jwtService;
    @Autowired private EntityManager em;

    @Test
    void qrTokenLifecycleSupportsRealZxingDecodingSecurityChecksAndReplayPrevention() throws Exception {
        User ownerA = createUser("Owner QR A", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User ownerB = createUser("Owner QR B", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User studentA = createUser("Student QR A", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User studentB = createUser("Student QR B", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqId = createBulkEquipment(ownerA, "Jetson NX Kit", 1, "300.00", "500.00");
        LocalDate today = LocalDate.now(IST);
        long bId = submitAndApproveBooking(ownerA, studentA, eqId, today, today.plusDays(2), 1);

        // Unauthorized token generation rejected (403 owner, 404 wrong student)
        mvc.perform(post("/api/v1/bookings/{id}/pickup-token", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/bookings/{id}/pickup-token", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(studentB)))
                .andExpect(status().isNotFound());

        // Student A generates valid pickup QR token & PNG payload decodes back cleanly via ZXing
        MvcResult tokRes = mvc.perform(post("/api/v1/bookings/{id}/pickup-token", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(studentA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.purpose").value("PICKUP"))
                .andExpect(jsonPath("$.data.qrPngDataUrl").isNotEmpty())
                .andReturn();
        JsonNode tokData = json.readTree(tokRes.getResponse().getContentAsString()).at("/data");
        String rawToken = tokData.get("token").asText();
        String dataUrl = tokData.get("qrPngDataUrl").asText();

        assertThat(dataUrl).startsWith("data:image/png;base64,");
        String base64Png = dataUrl.substring("data:image/png;base64,".length());
        BufferedImage qrImg = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(base64Png)));
        String decodedPayload = new MultiFormatReader()
                .decode(new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(qrImg))))
                .getText();
        assertThat(decodedPayload).isEqualTo(rawToken);

        // Token is hashed (never plaintext) in database
        BookingHandoverToken stored = tokenRepository.findByTokenHash(qrCodeService.sha256Hex(rawToken)).orElseThrow();
        assertThat(stored.getTokenHash()).hasSize(64).doesNotContain(rawToken);

        // Invalid token & cross-owner verification rejected
        mvc.perform(post("/api/v1/owner/handover/verify-token")
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new VerifyHandoverTokenRequest("PPQR1.invalid", null))))
                .andExpect(status().isNotFound());

        mvc.perform(post("/api/v1/owner/handover/verify-token")
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new VerifyHandoverTokenRequest(rawToken, null))))
                .andExpect(status().isNotFound());

        // Regenerate revokes first token cleanly
        MvcResult regenRes = mvc.perform(post("/api/v1/bookings/{id}/pickup-token", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(studentA)))
                .andExpect(status().isOk())
                .andReturn();
        String secondToken = json.readTree(regenRes.getResponse().getContentAsString()).at("/data/token").asText();
        assertThat(secondToken).isNotEqualTo(rawToken);
        assertThat(tokenRepository.findByTokenHash(qrCodeService.sha256Hex(rawToken)).orElseThrow().getStatus())
                .isEqualTo(HandoverTokenStatus.REVOKED);

        // Old revoked token fails verification
        mvc.perform(post("/api/v1/owner/handover/verify-token")
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new VerifyHandoverTokenRequest(rawToken, null))))
                .andExpect(status().isBadRequest());

        // Owner verifies second token (read-only preview leaves status ACTIVE & booking CONFIRMED!)
        mvc.perform(post("/api/v1/owner/handover/verify-token")
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new VerifyHandoverTokenRequest(secondToken, HandoverTokenPurpose.PICKUP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.booking.id").value(bId));
        assertThat(bookingRepository.findById(bId).orElseThrow().getStatus()).isEqualTo(BookingStatus.CONFIRMED);

        // Expired token rejection test (simulate expiry by setting expiresAt in past)
        BookingHandoverToken activeTok = tokenRepository.findByTokenHash(qrCodeService.sha256Hex(secondToken)).orElseThrow();
        activeTok.setExpiresAt(Instant.now().minusSeconds(60));
        tokenRepository.saveAndFlush(activeTok);

        mvc.perform(post("/api/v1/owner/handover/verify-token")
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new VerifyHandoverTokenRequest(secondToken, HandoverTokenPurpose.PICKUP))))
                .andExpect(status().isBadRequest());

        // Generate fresh token & confirm issue -> replay rejected cleanly (409)
        String freshToken = json.readTree(mvc.perform(post("/api/v1/bookings/{id}/pickup-token", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(studentA)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).at("/data/token").asText();

        mvc.perform(post("/api/v1/owner/bookings/{id}/issue", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new IssueBookingRequest(freshToken, List.of(), "Issued cleanly", null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.booking.status").value("ISSUED"));

        // Replaying consumed token -> 409 Conflict
        mvc.perform(post("/api/v1/owner/bookings/{id}/issue", bId)
                        .with(csrf()).header(AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new IssueBookingRequest(freshToken, List.of(), "Replay", null))))
                .andExpect(status().isConflict());
    }

    @Test
    void serializedIssueRollbackReturnInspectionDamagedMaintenanceAndWaitlistReevaluation() throws Exception {
        User owner = createUser("Owner Ser", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s1 = createUser("Student Ser 1", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s2 = createUser("Student Ser 2", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        long eqId = createBulkEquipment(owner, "RPLidar A3 Kit", 2, "250.00", "500.00");
        long asset1 = inventoryService.registerAsset(eqId, owner.getEmail(),
                new RegisterAssetRequest("LID-01", "SN-01", Condition.GOOD, "Primary", true, InventoryStatus.AVAILABLE, "Register asset")).id();
        long asset2 = inventoryService.registerAsset(eqId, owner.getEmail(),
                new RegisterAssetRequest("LID-02", "SN-02", Condition.GOOD, "Secondary", true, InventoryStatus.AVAILABLE, "Register asset")).id();

        LocalDate today = LocalDate.now(IST);
        long b1 = submitAndApproveBooking(owner, s1, eqId, today, today.plusDays(3), 2);
        long b2 = submitAndApproveBooking(owner, s2, eqId, today.plusDays(5), today.plusDays(8), 2);

        // Student 2 also joins FIFO waitlist for overlapping [today, today+3) window (already full -> WAITING)
        long eqSingle = createBulkEquipment(owner, "Scope 100MHz", 1, "200.00", "400.00");
        long bSingle = submitAndApproveBooking(owner, s1, eqSingle, today, today.plusDays(3), 1);
        WaitlistEntry wlSaved = waitlistRepository.findAll().stream()
                .filter(w -> w.getEquipment().getId().equals(eqSingle)).findFirst().orElse(null);
        assertThat(wlSaved).isNull();
        mvc.perform(post("/api/v1/waitlist")
                        .with(csrf()).header(AUTHORIZATION, bearer(s2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new JoinWaitlistRequest(eqSingle, today, today.plusDays(3), 1))))
                .andExpect(status().isCreated());

        // Serialized issue fails and rolls back completely if assetIds incomplete or duplicated
        String pickupTok = generateTokenViaApi(s1, b1, "pickup-token");
        mvc.perform(post("/api/v1/owner/bookings/{id}/issue", b1)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new IssueBookingRequest(pickupTok, List.of(asset1), "Missing second asset", null))))
                .andExpect(status().isBadRequest());
        assertThat(inventoryRepository.findById(eqId).orElseThrow().getAvailableQuantity()).isEqualTo(2);
        assertThat(assetRepository.findById(asset1).orElseThrow().getStatus()).isEqualTo(InventoryStatus.AVAILABLE);

        // Complete serialized issue of both assets
        mvc.perform(post("/api/v1/owner/bookings/{id}/issue", b1)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new IssueBookingRequest(pickupTok, List.of(asset1, asset2), "Issued both", null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignedAssets.length()").value(2));
        EquipmentInventory invIssued = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(invIssued.getAvailableQuantity()).isEqualTo(0);
        assertThat(invIssued.getIssuedQuantity()).isEqualTo(2);
        assertThat(invIssued.getTrackingMode()).isEqualTo(TrackingMode.HYBRID);

        // Issued booking cannot be cancelled (400)
        mvc.perform(post("/api/v1/owner/bookings/{id}/cancel", b1)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CancelBookingRequest("Try cancel after issue", null))))
                .andExpect(status().isBadRequest());

        // Generate Return QR -> partial damage return (1 good -> AVAILABLE, 1 damaged (asset2) -> MAINTENANCE + OPEN MaintenanceRecord)
        String retTok = generateTokenViaApi(s1, b1, "return-token");
        // Missing mandatory inspectionNotes (<3 chars) rejected
        mvc.perform(post("/api/v1/owner/bookings/{id}/return", b1)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ReturnBookingRequest(
                                retTok, ReturnCondition.GOOD, 0, "no", null, false, List.of(), null))))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/owner/bookings/{id}/return", b1)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ReturnBookingRequest(
                                retTok,
                                ReturnCondition.PARTIAL_DAMAGE,
                                1,
                                "Asset 1 clean; Asset 2 USB controller cracked.",
                                "Cracked USB-C controller on LID-02",
                                true,
                                List.of(
                                        new AssetReturnDecisionRequest(asset1, false, Condition.GOOD, "Clean"),
                                        new AssetReturnDecisionRequest(asset2, true, Condition.FAIR, "USB fault")
                                ),
                                null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.booking.status").value("RETURNED"))
                .andExpect(jsonPath("$.data.returnInspection.goodQuantity").value(1))
                .andExpect(jsonPath("$.data.returnInspection.maintenanceQuantity").value(1))
                .andExpect(jsonPath("$.data.returnInspection.maintenanceRecordId").isNumber());

        // Verify inventory buckets, asset statuses, maintenance ticket, and duplicate return blocked (409)
        EquipmentInventory invAfter = inventoryRepository.findById(eqId).orElseThrow();
        assertThat(invAfter.getIssuedQuantity()).isEqualTo(0);
        assertThat(invAfter.getAvailableQuantity()).isEqualTo(1);
        assertThat(invAfter.getMaintenanceQuantity()).isEqualTo(1);
        assertThat(assetRepository.findById(asset1).orElseThrow().getStatus()).isEqualTo(InventoryStatus.AVAILABLE);
        assertThat(assetRepository.findById(asset2).orElseThrow().getStatus()).isEqualTo(InventoryStatus.MAINTENANCE);
        assertThat(maintenanceRepository.findAll().stream()
                .filter(m -> m.getEquipment().getId().equals(eqId) && m.getStatus() == MaintenanceStatus.OPEN)
                .count()).isEqualTo(1L);

        // Future confirmed booking b2 (qty=2) now surfaces capacity conflict cleanly because 1 unit is under maintenance!
        mvc.perform(get("/api/v1/owner/bookings/conflict-report").header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirmedShortfallCount").value(1))
                .andExpect(jsonPath("$.data.alerts[0].bookingId").value(b2))
                .andExpect(jsonPath("$.data.alerts[0].shortfallQuantity").value(1));

        // Duplicate return attempt -> 409 & zero duplicate maintenance records
        mvc.perform(post("/api/v1/owner/bookings/{id}/return", b1)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ReturnBookingRequest(
                                retTok, ReturnCondition.GOOD, 0, "Duplicate", null, false, List.of(), null))))
                .andExpect(status().isConflict());
        assertThat(inspectionRepository.count()).isGreaterThanOrEqualTo(1L);

        // Good return on eqSingle triggers waitlist promotion notification (WAITING -> NOTIFIED)!
        String sTok = generateTokenViaApi(s1, bSingle, "pickup-token");
        mvc.perform(post("/api/v1/owner/bookings/{id}/issue", bSingle)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new IssueBookingRequest(sTok, List.of(), "Single issue", null))))
                .andExpect(status().isOk());
        String sRet = generateTokenViaApi(s1, bSingle, "return-token");
        mvc.perform(post("/api/v1/owner/bookings/{id}/return", bSingle)
                        .with(csrf()).header(AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ReturnBookingRequest(
                                sRet, ReturnCondition.GOOD, 0, "Returned spotless", null, false, List.of(), null))))
                .andExpect(status().isOk());

        WaitlistEntry promoted = waitlistRepository.findAll().stream()
                .filter(w -> w.getEquipment().getId().equals(eqSingle))
                .findFirst().orElseThrow();
        assertThat(promoted.getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
    }

    @Test
    void concurrentQrRedemptionDuplicateAssetsConcurrentReturnsCancelIssueRaceAndOverdueDetection() throws Exception {
        User owner = createUser("Owner Conc5G", Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s1 = createUser("Stu Conc 1", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User s2 = createUser("Stu Conc 2", Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        // 1. Concurrent QR redemption on bulk item -> 4 threads race -> exactly 1 succeeds
        long eqBulk = createBulkEquipment(owner, "Concurrent ESC", 2, "100.00", "200.00");
        LocalDate today = LocalDate.now(IST);
        long bRace = submitAndApproveBooking(owner, s1, eqBulk, today, today.plusDays(2), 1);
        String raceTok = generateTokenViaApi(s1, bRace, "pickup-token");

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> issueOutcomes = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            issueOutcomes.add(pool.submit((Callable<Integer>) () -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return mvc.perform(post("/api/v1/owner/bookings/{id}/issue", bRace)
                                .with(csrf()).header(AUTHORIZATION, bearer(owner))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(new IssueBookingRequest(raceTok, List.of(), "Race", null))))
                        .andReturn().getResponse().getStatus();
            }));
        }
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        go.countDown();
        int okIssues = 0;
        for (Future<Integer> f : issueOutcomes) {
            if (f.get(10, TimeUnit.SECONDS) == 200) okIssues++;
        }
        assertThat(okIssues).isEqualTo(1);
        assertThat(inventoryRepository.findById(eqBulk).orElseThrow().getIssuedQuantity()).isEqualTo(1);

        // Concurrent return race -> exactly 1 succeeds, 0 duplicate inspections
        String retRaceTok = generateTokenViaApi(s1, bRace, "return-token");
        CountDownLatch rReady = new CountDownLatch(threads);
        CountDownLatch rGo = new CountDownLatch(1);
        List<Future<Integer>> retOutcomes = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            retOutcomes.add(pool.submit(() -> {
                rReady.countDown();
                rGo.await(5, TimeUnit.SECONDS);
                return mvc.perform(post("/api/v1/owner/bookings/{id}/return", bRace)
                                .with(csrf()).header(AUTHORIZATION, bearer(owner))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(new ReturnBookingRequest(
                                        retRaceTok, ReturnCondition.DAMAGED, 1, "Damaged during sprint",
                                        "Burnt MOSFET", true, List.of(), null))))
                        .andReturn().getResponse().getStatus();
            }));
        }
        assertThat(rReady.await(5, TimeUnit.SECONDS)).isTrue();
        rGo.countDown();
        int okReturns = 0;
        for (Future<Integer> f : retOutcomes) {
            if (f.get(10, TimeUnit.SECONDS) == 200) okReturns++;
        }
        assertThat(okReturns).isEqualTo(1);
        assertThat(maintenanceRepository.findAll().stream()
                .filter(m -> m.getEquipment().getId().equals(eqBulk)).count()).isEqualTo(1L);

        // 2. Concurrent serialized asset contention: 2 bookings race to assign same asset -> max 1 wins
        long eqSer = createBulkEquipment(owner, "Servo Gimbal", 2, "150.00", "300.00");
        long sharedAsset = inventoryService.registerAsset(eqSer, owner.getEmail(),
                new RegisterAssetRequest("GIM-01", "SG-01", Condition.GOOD, null, true, InventoryStatus.AVAILABLE, "Register asset")).id();
        inventoryService.registerAsset(eqSer, owner.getEmail(),
                new RegisterAssetRequest("GIM-02", "SG-02", Condition.GOOD, null, true, InventoryStatus.AVAILABLE, "Register asset"));

        long bs1 = submitAndApproveBooking(owner, s1, eqSer, today, today.plusDays(2), 1);
        long bs2 = submitAndApproveBooking(owner, s2, eqSer, today, today.plusDays(2), 1);
        String t1 = generateTokenViaApi(s1, bs1, "pickup-token");
        String t2 = generateTokenViaApi(s2, bs2, "pickup-token");

        CountDownLatch aReady = new CountDownLatch(2);
        CountDownLatch aGo = new CountDownLatch(1);
        Future<Integer> fAsset1 = pool.submit(() -> {
            aReady.countDown();
            aGo.await(5, TimeUnit.SECONDS);
            return mvc.perform(post("/api/v1/owner/bookings/{id}/issue", bs1)
                            .with(csrf()).header(AUTHORIZATION, bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(new IssueBookingRequest(t1, List.of(sharedAsset), "Take 1", null))))
                    .andReturn().getResponse().getStatus();
        });
        Future<Integer> fAsset2 = pool.submit(() -> {
            aReady.countDown();
            aGo.await(5, TimeUnit.SECONDS);
            return mvc.perform(post("/api/v1/owner/bookings/{id}/issue", bs2)
                            .with(csrf()).header(AUTHORIZATION, bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(new IssueBookingRequest(t2, List.of(sharedAsset), "Take 2", null))))
                    .andReturn().getResponse().getStatus();
        });
        assertThat(aReady.await(5, TimeUnit.SECONDS)).isTrue();
        aGo.countDown();
        int assetWins = (fAsset1.get(10, TimeUnit.SECONDS) == 200 ? 1 : 0)
                + (fAsset2.get(10, TimeUnit.SECONDS) == 200 ? 1 : 0);
        assertThat(assetWins).isEqualTo(1);

        // 3. Cancellation vs Issue race: exactly 1 succeeds cleanly
        long eqRace = createBulkEquipment(owner, "Power Bench", 1, "100.00", "100.00");
        long bCancelIssue = submitAndApproveBooking(owner, s1, eqRace, today, today.plusDays(2), 1);
        String ciTok = generateTokenViaApi(s1, bCancelIssue, "pickup-token");
        CountDownLatch ciReady = new CountDownLatch(2);
        CountDownLatch ciGo = new CountDownLatch(1);
        Future<Integer> fIssue = pool.submit(() -> {
            ciReady.countDown();
            ciGo.await(5, TimeUnit.SECONDS);
            return mvc.perform(post("/api/v1/owner/bookings/{id}/issue", bCancelIssue)
                            .with(csrf()).header(AUTHORIZATION, bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(new IssueBookingRequest(ciTok, List.of(), "Issue", null))))
                    .andReturn().getResponse().getStatus();
        });
        Future<Integer> fCancel = pool.submit(() -> {
            ciReady.countDown();
            ciGo.await(5, TimeUnit.SECONDS);
            return mvc.perform(post("/api/v1/owner/bookings/{id}/cancel", bCancelIssue)
                            .with(csrf()).header(AUTHORIZATION, bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(new CancelBookingRequest("Cancel race", null))))
                    .andReturn().getResponse().getStatus();
        });
        assertThat(ciReady.await(5, TimeUnit.SECONDS)).isTrue();
        ciGo.countDown();
        int ciWins = (fIssue.get(10, TimeUnit.SECONDS) == 200 ? 1 : 0)
                + (fCancel.get(10, TimeUnit.SECONDS) == 200 ? 1 : 0);
        assertThat(ciWins).isEqualTo(1);

        // 4. Overdue rental detection & impact on future availability
        long eqOverdue = createBulkEquipment(owner, "Laser Scanner", 1, "500.00", "1000.00");
        long bOverdue = submitAndApproveBooking(owner, s1, eqOverdue, today, today.plusDays(2), 1);
        String odTok = generateTokenViaApi(s1, bOverdue, "pickup-token");
        handoverService.issueEquipment(bOverdue, owner.getEmail(), new IssueBookingRequest(odTok, List.of(), "Issued", null));

        // Future confirmed booking for next week while unit 1/1 is still out overdue
        long bFuture = submitAndApproveBooking(owner, s2, eqOverdue, today.plusDays(4), today.plusDays(6), 1);

        // Move bOverdue's dates into past so endDate < today (overdue ISSUED custody)
        Booking overdueEntity = bookingRepository.findById(bOverdue).orElseThrow();
        overdueEntity.setStartDate(today.minusDays(4));
        overdueEntity.setEndDate(today.minusDays(1));
        bookingRepository.saveAndFlush(overdueEntity);

        // Overdue summary & conflict detection catch overdue rental immediately without auto-returning it!
        mvc.perform(get("/api/v1/owner/handover/overdue").header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].bookingId").value(bOverdue))
                .andExpect(jsonPath("$.data[0].daysOverdue").value(1));
        mvc.perform(get("/api/v1/bookings/overdue-summary").header(AUTHORIZATION, bearer(s1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.overdueCount").value(1));
        mvc.perform(get("/api/v1/owner/bookings/conflict-report").header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.alerts[?(@.bookingId == " + bFuture + ")].causes[0]").value("OVERDUE_ISSUED"));

        pool.shutdownNow();
    }

    private long submitAndApproveBooking(User owner, User student, long eqId, LocalDate s, LocalDate e, int qty) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/bookings")
                        .with(csrf()).header(AUTHORIZATION, bearer(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new CreateBookingRequest(eqId, s, e, qty, "Handover test"))))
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

    private String generateTokenViaApi(User student, long bookingId, String suffix) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/bookings/{id}/" + suffix, bookingId)
                        .with(csrf()).header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(res.getResponse().getContentAsString()).at("/data/token").asText();
    }

    private User createUser(String name, Role role, VerificationStatus verif, AccountStatus status) {
        User u = new User();
        u.setFullName(name);
        u.setEmail("qr5g-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        u.setPasswordHash("hashed");
        u.setRole(role);
        u.setVerificationStatus(verif);
        u.setAccountStatus(status);
        u.setInstitutionName("ProtoPool Hardware Lab");
        return userRepository.saveAndFlush(u);
    }

    private long createBulkEquipment(User owner, String name, int qty, String rate, String deposit) {
        return equipmentService.create(owner.getEmail(), new Input(
                name, firstCategoryId(), "Brand5G", "M5G",
                "Equipment listing for Phase 5G custody integration testing.",
                "Bay-5G", qty, Condition.GOOD,
                new BigDecimal(rate), new BigDecimal(deposit),
                null, Map.of("Power", "24V"), null
        )).id();
    }

    private long firstCategoryId() {
        return em.createQuery("SELECT c FROM EquipmentCategory c ORDER BY c.id", EquipmentCategory.class)
                .setMaxResults(1)
                .getSingleResult()
                .getId();
    }

    private String bearer(User u) {
        return "Bearer " + jwtService.generateToken(u);
    }
}
