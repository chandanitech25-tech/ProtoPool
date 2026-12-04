package com.protopool.booking;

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
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:protopool_wl5d_conc;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=10000",
                "spring.datasource.hikari.maximum-pool-size=16"
        }
)
@ActiveProfiles("test")
class WaitlistConcurrencyIntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @LocalServerPort private int port;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private WaitlistQueueRepository waitlistRepository;
    @Autowired private WaitlistPromotionService promotionService;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void concurrentDuplicateJoinsNotifyWorkersAndConversionsAreStrictlySerialized() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User holder = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        User waiter1 = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        User waiter2 = createUser(Role.STUDENT, VerificationStatus.VERIFIED);

        long eqId = createEquipment(owner, "Waitlist Race Arm", 1);
        LocalDate start = LocalDate.now(IST).plusDays(5);
        LocalDate end = start.plusDays(3);

        // Confirm holder booking so equipment becomes unavailable
        long holderBookingId = createBookingViaHttp(holder, eqId, start, end, 1);
        assertThat(postJson("/api/v1/owner/bookings/" + holderBookingId + "/approve",
                jwtService.generateToken(owner), "{}").statusCode()).isEqualTo(200);

        // 1. Concurrent duplicate join by waiter1 (6 parallel threads) -> strictly 1 created (201), 5 conflict (409)
        String joinPayload = json.writeValueAsString(new JoinWaitlistRequest(eqId, start, end, 1));
        String waiter1Token = jwtService.generateToken(waiter1);
        List<Integer> joinCodes = runConcurrent(6, i -> postJson("/api/v1/waitlist", waiter1Token, joinPayload).statusCode());
        assertThat(joinCodes.stream().filter(c -> c == 201).count()).isEqualTo(1);
        assertThat(joinCodes.stream().filter(c -> c == 409).count()).isEqualTo(5);

        // Waiter2 joins cleanly at FIFO #2
        HttpResponse<String> w2Resp = postJson("/api/v1/waitlist", jwtService.generateToken(waiter2), joinPayload);
        assertThat(w2Resp.statusCode()).isEqualTo(201);
        long w1Id = waitlistRepository.findFifoQueueByEquipmentAndStatus(eqId, WaitlistStatus.WAITING).get(0).getId();

        // Cancel holder booking via direct cancel -> AFTER_COMMIT notifies w1Id; now reset w1Id back to WAITING
        // to simulate 6 concurrent notification workers racing for the newly available slot!
        assertThat(postJson("/api/v1/bookings/" + holderBookingId + "/cancel",
                jwtService.generateToken(holder), "{}").statusCode()).isEqualTo(200);
        WaitlistEntry w1Row = waitlistRepository.findById(w1Id).orElseThrow();
        assertThat(w1Row.getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        w1Row.setStatus(WaitlistStatus.WAITING);
        w1Row.setNotifiedAt(null);
        w1Row.setExpiresAt(null);
        waitlistRepository.saveAndFlush(w1Row);

        // 2. Concurrent notification evaluation across 6 workers -> strictly 1 notification transition!
        CountDownLatch ready = new CountDownLatch(6);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<Integer>> notifyCounts = new ArrayList<>();
            Instant now = Instant.now();
            for (int i = 0; i < 6; i++) {
                notifyCounts.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                    WaitlistReconcileResponse r = promotionService.evaluateEquipmentQueueAt(eqId, now);
                    return r.notifiedCount();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            int totalNotified = 0;
            for (Future<Integer> f : notifyCounts) {
                totalNotified += f.get(20, TimeUnit.SECONDS);
            }
            assertThat(totalNotified).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        // 3. Concurrent booking conversions (6 threads) -> strictly 1 creates PENDING booking (201), 5 get 409 Conflict!
        List<Integer> convertCodes = runConcurrent(6, i ->
                postJson("/api/v1/waitlist/" + w1Id + "/convert", waiter1Token, "{}").statusCode());
        assertThat(convertCodes.stream().filter(c -> c == 201).count()).isEqualTo(1);
        assertThat(convertCodes.stream().filter(c -> c == 409).count()).isEqualTo(5);

        long waiter1Bookings = bookingRepository.findAll().stream()
                .filter(b -> b.getStudent().getId().equals(waiter1.getId()) && b.getEquipment().getId().equals(eqId))
                .filter(b -> b.getStatus() == BookingStatus.PENDING)
                .count();
        assertThat(waiter1Bookings).isEqualTo(1);
    }

    @Test
    void concurrentConversionVsExpiryRacesProduceConsistentOutcome() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User holder = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        User waiter = createUser(Role.STUDENT, VerificationStatus.VERIFIED);

        long eqId = createEquipment(owner, "Expiry Conversion Race", 1);
        LocalDate start = LocalDate.now(IST).plusDays(8);
        LocalDate end = start.plusDays(2);

        long bookingId = createBookingViaHttp(holder, eqId, start, end, 1);
        postJson("/api/v1/owner/bookings/" + bookingId + "/approve", jwtService.generateToken(owner), "{}");
        String waiterToken = jwtService.generateToken(waiter);
        long wlId = json.readTree(postJson("/api/v1/waitlist", waiterToken,
                json.writeValueAsString(new JoinWaitlistRequest(eqId, start, end, 1))).body()).at("/data/id").asLong();
        postJson("/api/v1/bookings/" + bookingId + "/cancel", jwtService.generateToken(holder), "{}");

        // Mark notification expired and race convert vs reconcile expiry concurrently
        WaitlistEntry entry = waitlistRepository.findById(wlId).orElseThrow();
        Instant now = Instant.now();
        entry.setExpiresAt(now.minus(5, ChronoUnit.MINUTES));
        waitlistRepository.saveAndFlush(entry);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> convertFuture = pool.submit(() -> {
                ready.countDown();
                assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                return postJson("/api/v1/waitlist/" + wlId + "/convert", waiterToken, "{}").statusCode();
            });
            Future<Integer> expireFuture = pool.submit(() -> {
                ready.countDown();
                assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                return promotionService.reconcileAndExpireAllAt(now).expiredCount();
            });

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            assertThat(convertFuture.get(20, TimeUnit.SECONDS)).isEqualTo(409);
            assertThat(expireFuture.get(20, TimeUnit.SECONDS)).isGreaterThanOrEqualTo(1);
            assertThat(waitlistRepository.findById(wlId).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.EXPIRED);
        } finally {
            pool.shutdownNow();
        }
    }

    private List<Integer> runConcurrent(int threads, IntTask task) throws Exception {
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                Callable<Integer> c = () -> {
                    ready.countDown();
                    assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                    return task.run(idx);
                };
                futures.add(pool.submit(c));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> f : futures) {
                codes.add(f.get(20, TimeUnit.SECONDS));
            }
            return codes;
        } finally {
            pool.shutdownNow();
        }
    }

    private long createBookingViaHttp(User student, long eqId, LocalDate start, LocalDate end, int qty) throws Exception {
        HttpResponse<String> resp = postJson("/api/v1/bookings", jwtService.generateToken(student),
                json.writeValueAsString(new CreateBookingRequest(eqId, start, end, qty, "Setup")));
        assertThat(resp.statusCode()).isEqualTo(201);
        return json.readTree(resp.body()).at("/data/id").asLong();
    }

    private HttpResponse<String> postJson(String path, String token, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
    }

    private User createUser(Role role, VerificationStatus verif) {
        User user = new User();
        user.setFullName(role.name() + " WL Conc");
        user.setEmail("wlc-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(AccountStatus.ACTIVE);
        return userRepository.saveAndFlush(user);
    }

    private long createEquipment(User owner, String name, int qty) {
        Long categoryId = jdbcTemplate.queryForObject(
                "SELECT id FROM equipment_categories ORDER BY id LIMIT 1",
                Long.class
        );
        return equipmentService.create(owner.getEmail(), new Input(
                name, categoryId, "BrandWC", "Model-WC",
                "Equipment listing for FIFO waitlist concurrency tests.",
                "Concurrency Bay 3", qty, Condition.GOOD,
                new BigDecimal("175.00"), new BigDecimal("350.00"), null, null, null
        )).id();
    }

    @FunctionalInterface
    private interface IntTask {
        int run(int index) throws Exception;
    }
}
