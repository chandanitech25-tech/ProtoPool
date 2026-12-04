package com.protopool.booking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.model.Booking;
import com.protopool.booking.repository.BookingItemRepository;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.equipment.EquipmentCategory;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
                "spring.datasource.url=jdbc:h2:mem:protopool_book_conc;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=10000",
                "spring.datasource.hikari.maximum-pool-size=16"
        }
)
@ActiveProfiles("test")
class BookingConcurrencyIntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @LocalServerPort private int port;
    @Autowired private UserRepository userRepository;
    @Autowired private EquipmentService equipmentService;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private BookingItemRepository bookingItemRepository;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void simultaneousIdenticalSubmissionsCreateStrictlyOnePendingBooking() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Concurrent Duplicate Test Bot", 3, "180.00", "400.00");

        LocalDate today = LocalDate.now(IST);
        String body = json.writeValueAsString(new CreateBookingRequest(
                eqId, today.plusDays(3), today.plusDays(6), 2, "Race duplicate check"));
        String token = jwtService.generateToken(student);

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        HttpClient client = HttpClient.newHttpClient();

        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<Integer> task = () -> {
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/bookings"))
                            .timeout(Duration.ofSeconds(15))
                            .header("Authorization", "Bearer " + token)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build();
                    HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                    return resp.statusCode();
                };
                futures.add(pool.submit(task));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int createdCount = 0;
            int conflictCount = 0;
            for (Future<Integer> future : futures) {
                int code = future.get(20, TimeUnit.SECONDS);
                if (code == 201) {
                    createdCount++;
                } else if (code == 409) {
                    conflictCount++;
                } else {
                    throw new AssertionError("Unexpected HTTP status during concurrent duplicate test: " + code);
                }
            }
            assertThat(createdCount).isEqualTo(1);
            assertThat(conflictCount).isEqualTo(threads - 1);

            List<Booking> persisted = bookingRepository.findAll().stream()
                    .filter(b -> b.getEquipment().getId().equals(eqId) && b.getStudent().getId().equals(student.getId()))
                    .toList();
            assertThat(persisted).hasSize(1);
            assertThat(bookingItemRepository.findByBookingIdOrderByIdAsc(persisted.get(0).getId())).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void simultaneousBookingsFromDistinctStudentsSucceedWithUniqueReferences() throws Exception {
        User owner = createUser(Role.OWNER, VerificationStatus.VERIFIED);
        long eqId = createEquipment(owner, "Multi-Student Shared Arm", 2, "250.00", "500.00");

        int studentsCount = 5;
        List<User> students = new ArrayList<>();
        for (int i = 0; i < studentsCount; i++) {
            students.add(createUser(Role.STUDENT, VerificationStatus.VERIFIED));
        }

        LocalDate today = LocalDate.now(IST);
        CountDownLatch ready = new CountDownLatch(studentsCount);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(studentsCount);
        HttpClient client = HttpClient.newHttpClient();

        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < studentsCount; i++) {
                User st = students.get(i);
                int offset = i + 2;
                futures.add(pool.submit(() -> {
                    String payload = json.writeValueAsString(new CreateBookingRequest(
                            eqId, today.plusDays(offset), today.plusDays(offset + 2), 1, "Team " + offset));
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/bookings"))
                            .timeout(Duration.ofSeconds(15))
                            .header("Authorization", "Bearer " + jwtService.generateToken(st))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(payload))
                            .build();
                    HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                    assertThat(resp.statusCode()).as("Response: %s", resp.body()).isEqualTo(201);
                    JsonNode root = json.readTree(resp.body());
                    return root.at("/data/bookingReference").asText();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            Set<String> references = new HashSet<>();
            for (Future<String> future : futures) {
                references.add(future.get(20, TimeUnit.SECONDS));
            }
            assertThat(references).hasSize(studentsCount);
        } finally {
            pool.shutdownNow();
        }
    }

    private User createUser(Role role, VerificationStatus verif) {
        User user = new User();
        user.setFullName(role.name() + " Concurrency");
        user.setEmail("conc-" + role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setVerificationStatus(verif);
        user.setAccountStatus(AccountStatus.ACTIVE);
        return userRepository.saveAndFlush(user);
    }

    private long createEquipment(User owner, String name, int qty, String rate, String deposit) {
        Long categoryId = jdbcTemplate.queryForObject(
                "SELECT id FROM equipment_categories ORDER BY id LIMIT 1",
                Long.class
        );
        return equipmentService.create(owner.getEmail(), new Input(
                name, categoryId, "BrandC", "Model-C",
                "Equipment listing for multithreaded booking concurrency tests.",
                "Concurrency Bay", qty, Condition.GOOD,
                new BigDecimal(rate), new BigDecimal(deposit), null, Map.of("Axis", "6-DOF"), null
        )).id();
    }
}
