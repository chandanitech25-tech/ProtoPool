package com.protopool.booking;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.service.BookingExpiryService;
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
import java.util.Map;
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
                "spring.datasource.url=jdbc:h2:mem:protopool_book5c_conc;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=10000",
                "spring.datasource.hikari.maximum-pool-size=16"
        }
)
@ActiveProfiles("test")
class BookingLifecycleConcurrencyIntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @LocalServerPort private int port;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private BookingExpiryService expiryService;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void concurrentOverlappingApprovalsRespectCapacityWhileNonOverlappingAllConfirm() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Concurrent Approval Drone", 2);
        String ownerToken = jwtService.generateToken(owner);

        LocalDate today = LocalDate.now(IST);
        LocalDate overlapStart = today.plusDays(4);
        LocalDate overlapEnd = today.plusDays(7);

        List<Long> overlappingIds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
            overlappingIds.add(createBookingViaHttp(student, eqId, overlapStart, overlapEnd, 1));
        }

        // Fire 5 parallel approvals for [D+4, D+7) when capacity is 2 -> strictly 2 OK (200), 3 Conflict (409)
        List<Integer> overlapResults = fireParallelPosts(overlappingIds.stream()
                .map(id -> Map.entry("/api/v1/owner/bookings/" + id + "/approve", ownerToken))
                .toList());

        assertThat(overlapResults.stream().filter(c -> c == 200).count()).isEqualTo(2);
        assertThat(overlapResults.stream().filter(c -> c == 409).count()).isEqualTo(3);

        long confirmedOverlapCount = overlappingIds.stream()
                .map(id -> bookingRepository.findById(id).orElseThrow().getStatus())
                .filter(s -> s == BookingStatus.CONFIRMED)
                .count();
        assertThat(confirmedOverlapCount).isEqualTo(2);

        // Non-overlapping full-capacity requests after overlapEnd ([D+7, D+9) and [D+9, D+11)) BOTH confirm concurrently!
        User stNon1 = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        User stNon2 = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        long bNon1 = createBookingViaHttp(stNon1, eqId, overlapEnd, overlapEnd.plusDays(2), 2);
        long bNon2 = createBookingViaHttp(stNon2, eqId, overlapEnd.plusDays(2), overlapEnd.plusDays(4), 2);

        List<Integer> nonOverlapResults = fireParallelPosts(List.of(
                Map.entry("/api/v1/owner/bookings/" + bNon1 + "/approve", ownerToken),
                Map.entry("/api/v1/owner/bookings/" + bNon2 + "/approve", ownerToken)
        ));
        assertThat(nonOverlapResults).containsExactly(200, 200);
    }

    @Test
    void concurrentApprovalVsCancellationProducesStrictConsistentFinalState() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Approve vs Cancel Rig", 1);

        LocalDate start = LocalDate.now(IST).plusDays(6);
        long bookingId = createBookingViaHttp(student, eqId, start, start.plusDays(2), 1);

        String ownerToken = jwtService.generateToken(owner);
        String studentToken = jwtService.generateToken(student);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        HttpClient client = HttpClient.newHttpClient();

        try {
            Future<Integer> approveFuture = pool.submit(() -> {
                ready.countDown();
                assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                return sendPost(client, "/api/v1/owner/bookings/" + bookingId + "/approve", ownerToken, "{}");
            });
            Future<Integer> cancelFuture = pool.submit(() -> {
                ready.countDown();
                assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                return sendPost(client, "/api/v1/bookings/" + bookingId + "/cancel", studentToken, "{}");
            });

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            int approveStatus = approveFuture.get(20, TimeUnit.SECONDS);
            int cancelStatus = cancelFuture.get(20, TimeUnit.SECONDS);
            BookingStatus finalStatus = bookingRepository.findById(bookingId).orElseThrow().getStatus();

            // Two valid serial outcomes:
            // (a) Cancel won first -> cancel=200, approve=400, final=CANCELLED
            // (b) Approve won first -> approve=200, then cancel transitioned CONFIRMED->CANCELLED (200), final=CANCELLED
            assertThat(cancelStatus).isEqualTo(200);
            assertThat(approveStatus).isIn(200, 400);
            assertThat(finalStatus).isEqualTo(BookingStatus.CANCELLED);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentApprovalVsExpiryAndMultiSchedulerSweepRemainStrictlySafe() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User s1 = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Expiry Race Laser", 2);

        LocalDate start = LocalDate.now(IST).plusDays(5);
        long expiredCandidateId = createBookingViaHttp(s1, eqId, start, start.plusDays(2), 1);

        // Set deadline to past so booking is eligible for expiry AND rejected if owner races to approve
        Instant now = Instant.now();
        Booking row = bookingRepository.findById(expiredCandidateId).orElseThrow();
        row.setExpiresAt(now.minus(5, ChronoUnit.MINUTES));
        bookingRepository.saveAndFlush(row);

        String ownerToken = jwtService.generateToken(owner);
        int workerThreads = 4;
        CountDownLatch ready = new CountDownLatch(workerThreads + 1);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(workerThreads + 1);
        HttpClient client = HttpClient.newHttpClient();

        try {
            Future<Integer> approveFuture = pool.submit(() -> {
                ready.countDown();
                assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                return sendPost(client, "/api/v1/owner/bookings/" + expiredCandidateId + "/approve", ownerToken, "{}");
            });
            List<Future<Boolean>> expiryFutures = new ArrayList<>();
            for (int i = 0; i < workerThreads; i++) {
                expiryFutures.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                    return expiryService.expireSingleBooking(expiredCandidateId, now);
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            int approveCode = approveFuture.get(20, TimeUnit.SECONDS);
            assertThat(approveCode).isEqualTo(409);

            int transitions = 0;
            for (Future<Boolean> f : expiryFutures) {
                if (Boolean.TRUE.equals(f.get(20, TimeUnit.SECONDS))) {
                    transitions++;
                }
            }
            assertThat(transitions).isEqualTo(1);
            assertThat(bookingRepository.findById(expiredCandidateId).orElseThrow().getStatus())
                    .isEqualTo(BookingStatus.EXPIRED);
        } finally {
            pool.shutdownNow();
        }
    }

    private long createBookingViaHttp(User student, long eqId, LocalDate start, LocalDate end, int qty) throws Exception {
        String body = json.writeValueAsString(new CreateBookingRequest(eqId, start, end, qty, "Concurrency lifecycle test"));
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/bookings"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + jwtService.generateToken(student))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> resp = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).as("Create booking resp: %s", resp.body()).isEqualTo(201);
        return json.readTree(resp.body()).at("/data/id").asLong();
    }

    private List<Integer> fireParallelPosts(List<Map.Entry<String, String>> calls) throws Exception {
        CountDownLatch ready = new CountDownLatch(calls.size());
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        HttpClient client = HttpClient.newHttpClient();
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (Map.Entry<String, String> entry : calls) {
                Callable<Integer> c = () -> {
                    ready.countDown();
                    assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                    return sendPost(client, entry.getKey(), entry.getValue(), "{}");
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

    private int sendPost(HttpClient client, String path, String token, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(req, HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private User createUser(Role role, VerificationStatus verif) {
        User user = new User();
        user.setFullName(role.name() + " Lifecycle Conc");
        user.setEmail("lconc-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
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
                name, categoryId, "BrandLC", "Model-LC",
                "Equipment listing for lifecycle concurrency verification.",
                "Concurrency Bay 2", qty, Condition.GOOD,
                new BigDecimal("200.00"), new BigDecimal("500.00"), null, null, null
        )).id();
    }
}
