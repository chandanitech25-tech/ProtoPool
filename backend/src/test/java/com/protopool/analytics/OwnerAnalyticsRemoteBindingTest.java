package com.protopool.analytics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.analytics.dto.AnalyticsDtos.AnalyticsSummary;
import com.protopool.analytics.dto.AnalyticsDtos.DemandForecastSection;
import com.protopool.analytics.dto.AnalyticsDtos.OwnerAnalyticsReport;
import com.protopool.analytics.service.OwnerAnalyticsService;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.WaitlistQueueRepository;
import com.protopool.booking.service.BookingAvailabilityService;
import com.protopool.engineering.repository.EquipmentCoaSpecRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.inventory.service.InventoryService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.service.UserService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies internal Vercel service binding HTTP integration and deterministic fallback in {@link OwnerAnalyticsService}.
 */
class OwnerAnalyticsRemoteBindingTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void usesInternalRemotePythonServiceWhenConfiguredAndFallsBackOnError() throws Exception {
        UserService userService = mock(UserService.class);
        InventoryService inventoryService = mock(InventoryService.class);
        BookingAvailabilityService availabilityService = mock(BookingAvailabilityService.class);
        BookingRepository bookingRepository = mock(BookingRepository.class);
        WaitlistQueueRepository waitlistRepository = mock(WaitlistQueueRepository.class);
        MaintenanceRecordRepository maintenanceRepository = mock(MaintenanceRecordRepository.class);
        EquipmentCoaSpecRepository coaSpecRepository = mock(EquipmentCoaSpecRepository.class);

        User owner = mock(User.class);
        when(owner.getId()).thenReturn(42L);
        when(owner.getRole()).thenReturn(Role.OWNER);
        when(owner.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
        when(owner.getVerificationStatus()).thenReturn(VerificationStatus.VERIFIED);
        when(userService.getUserByEmail("owner@protopool.local")).thenReturn(owner);
        when(availabilityService.currentBusinessDate()).thenReturn(LocalDate.of(2026, 12, 5));
        when(inventoryService.listOwnerInventories("owner@protopool.local", null, false)).thenReturn(List.of());
        when(bookingRepository.findAllByOwnerIdOrderByRequestedAtDescIdDesc(42L)).thenReturn(List.of());
        when(waitlistRepository.findByEquipmentOwnerIdOrderByJoinedAtDescIdDesc(42L)).thenReturn(List.of());
        when(maintenanceRepository.findAllDetailedByOwnerId(42L)).thenReturn(List.of());
        when(coaSpecRepository.findByEquipmentIdIn(List.of())).thenReturn(List.of());

        AtomicReference<String> receivedPath = new AtomicReference<>();
        AtomicReference<String> receivedBody = new AtomicReference<>();

        OwnerAnalyticsReport remoteReport = new OwnerAnalyticsReport(
                "2026-12-05",
                new AnalyticsSummary(
                        "PYTHON_PANDAS_NUMPY",
                        0, 0, 0, 0, 0,
                        null,
                        BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                        0, 0,
                        null, 0,
                        "Estimated rental revenue",
                        "Verified savings note"
                ),
                List.of(),
                List.of(),
                new DemandForecastSection(
                        "INSUFFICIENT_DATA", false, "Linear Trend + 3-Week Moving Average Ensemble",
                        0, 0, null, "No history", List.of(), List.of()
                )
        );
        byte[] responseBytes = objectMapper.writeValueAsBytes(remoteReport);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/analyze", exchange -> {
                receivedPath.set(exchange.getRequestURI().getPath());
                receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, responseBytes.length);
                exchange.getResponseBody().write(responseBytes);
                exchange.close();
            });
            server.start();

            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            OwnerAnalyticsService service = new OwnerAnalyticsService(
                    userService, inventoryService, availabilityService,
                    bookingRepository, waitlistRepository, maintenanceRepository, coaSpecRepository,
                    objectMapper, true, "/nonexistent-python", "/nonexistent-script.py", baseUrl
            );

            OwnerAnalyticsReport result = service.generateOwnerReport("owner@protopool.local");
            assertThat(receivedPath.get()).isEqualTo("/analyze");
            assertThat(receivedBody.get()).contains("\"generatedDate\":\"2026-12-05\"");
            assertThat(result.summary().engineUsed()).isEqualTo("PYTHON_PANDAS_NUMPY");

            OwnerAnalyticsService brokenRemote = new OwnerAnalyticsService(
                    userService, inventoryService, availabilityService,
                    bookingRepository, waitlistRepository, maintenanceRepository, coaSpecRepository,
                    objectMapper, true, "/nonexistent-python", "/nonexistent-script.py",
                    baseUrl + "nonexistent-prefix"
            );
            OwnerAnalyticsReport fallbackResult = brokenRemote.generateOwnerReport("owner@protopool.local");
            assertThat(fallbackResult.summary().engineUsed()).isEqualTo("JAVA_FALLBACK");
        } finally {
            server.stop(0);
        }
    }
}
