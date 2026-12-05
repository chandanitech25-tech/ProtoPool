package com.protopool.analytics.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.analytics.dto.AnalyticsDtos.AnalyticsSummary;
import com.protopool.analytics.dto.AnalyticsDtos.CategoryDemandMetric;
import com.protopool.analytics.dto.AnalyticsDtos.DemandForecastSection;
import com.protopool.analytics.dto.AnalyticsDtos.DemandHistoryPoint;
import com.protopool.analytics.dto.AnalyticsDtos.DemandProjectionPoint;
import com.protopool.analytics.dto.AnalyticsDtos.EquipmentPerformanceMetric;
import com.protopool.analytics.dto.AnalyticsDtos.OwnerAnalyticsReport;
import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistStatus;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.WaitlistQueueRepository;
import com.protopool.booking.service.BookingAvailabilityService;
import com.protopool.common.exception.ForbiddenOperationException;
import com.protopool.engineering.model.EquipmentCoaSpec;
import com.protopool.engineering.repository.EquipmentCoaSpecRepository;
import com.protopool.inventory.dto.InventoryDtos.InventorySnapshot;
import com.protopool.inventory.model.MaintenanceRecord;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.inventory.service.InventoryService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.service.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Generates owner operational analytics, honest financial summaries, and demand forecasts.
 * Executes ProtoPool's Python Pandas/NumPy pipeline when available and transparently falls back
 * to a deterministic identical Java computation if the Python runtime is unavailable.
 */
@Service
@Transactional(readOnly = true)
public class OwnerAnalyticsService {

    private static final Logger log = LoggerFactory.getLogger(OwnerAnalyticsService.class);
    private static final int UTILIZATION_WINDOW_DAYS = 30;
    private static final int MIN_FORECAST_WEEKS = 4;
    private static final int MIN_FORECAST_BOOKINGS = 3;
    private static final Set<BookingStatus> REVENUE_STATUSES =
            Set.of(BookingStatus.CONFIRMED, BookingStatus.ISSUED, BookingStatus.RETURNED);
    private static final Set<BookingStatus> UTILIZED_STATUSES =
            Set.of(BookingStatus.ISSUED, BookingStatus.RETURNED);

    private final UserService userService;
    private final InventoryService inventoryService;
    private final BookingAvailabilityService availabilityService;
    private final BookingRepository bookingRepository;
    private final WaitlistQueueRepository waitlistRepository;
    private final MaintenanceRecordRepository maintenanceRepository;
    private final EquipmentCoaSpecRepository coaSpecRepository;
    private final ObjectMapper objectMapper;
    private final boolean pythonEnabled;
    private final String configuredPythonBin;
    private final String configuredScriptPath;
    private final String configuredServiceBaseUrl;
    private final HttpClient httpClient;

    @Autowired
    public OwnerAnalyticsService(
            UserService userService,
            InventoryService inventoryService,
            BookingAvailabilityService availabilityService,
            BookingRepository bookingRepository,
            WaitlistQueueRepository waitlistRepository,
            MaintenanceRecordRepository maintenanceRepository,
            EquipmentCoaSpecRepository coaSpecRepository,
            ObjectMapper objectMapper,
            @Value("${protopool.analytics.python-enabled:true}") boolean pythonEnabled,
            @Value("${protopool.analytics.python-bin:/usr/bin/python3}") String configuredPythonBin,
            @Value("${protopool.analytics.script-path:}") String configuredScriptPath,
            @Value("${protopool.analytics.service-url:}") String configuredServiceUrl
    ) {
        this.userService = userService;
        this.inventoryService = inventoryService;
        this.availabilityService = availabilityService;
        this.bookingRepository = bookingRepository;
        this.waitlistRepository = waitlistRepository;
        this.maintenanceRepository = maintenanceRepository;
        this.coaSpecRepository = coaSpecRepository;
        this.objectMapper = objectMapper;
        this.pythonEnabled = pythonEnabled;
        this.configuredPythonBin = configuredPythonBin;
        this.configuredScriptPath = configuredScriptPath;
        this.configuredServiceBaseUrl = normalizeServiceBaseUrl(configuredServiceUrl);
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    public OwnerAnalyticsReport generateOwnerReport(String ownerEmail) {
        User owner = requireVerifiedOwner(ownerEmail);
        LocalDate today = availabilityService.currentBusinessDate();

        List<InventorySnapshot> inventories = inventoryService.listOwnerInventories(ownerEmail, null, false);
        List<Booking> bookings = bookingRepository.findAllByOwnerIdOrderByRequestedAtDescIdDesc(owner.getId());
        List<WaitlistEntry> waitlist = waitlistRepository.findByEquipmentOwnerIdOrderByJoinedAtDescIdDesc(owner.getId());
        List<MaintenanceRecord> maintenance = maintenanceRepository.findAllDetailedByOwnerId(owner.getId());

        Map<Long, BigDecimal> refPurchaseByEq = coaSpecRepository.findByEquipmentIdIn(
                        inventories.stream().map(InventorySnapshot::equipmentId).toList()
                ).stream()
                .filter(s -> s.getReferencePurchasePriceInr() != null)
                .collect(Collectors.toMap(
                        EquipmentCoaSpec::getEquipmentId,
                        EquipmentCoaSpec::getReferencePurchasePriceInr
                ));

        if (pythonEnabled) {
            OwnerAnalyticsReport pythonReport = tryComputeViaPython(
                    today, inventories, bookings, waitlist, maintenance, refPurchaseByEq
            );
            if (pythonReport != null) {
                return pythonReport;
            }
        }

        return computeJavaFallback(today, inventories, bookings, waitlist, maintenance, refPurchaseByEq);
    }

    public void streamAnalyticsCsv(String ownerEmail, OutputStream out) throws IOException {
        OwnerAnalyticsReport r = generateOwnerReport(ownerEmail);
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        writeCsvRow(writer, "Section", "Metric / Name", "Bookings", "Unit-Days", "Utilization %",
                "Est. Rental Revenue (INR)", "Maint. Cost (INR)", "Active Waitlist", "Notes");
        AnalyticsSummary s = r.summary();
        writeCsvRow(writer, "SUMMARY", "Fleet KPI Overview",
                String.valueOf(s.totalBookings()),
                String.valueOf(s.totalUnitDaysRented()),
                s.fleetUtilizationPct() != null ? s.fleetUtilizationPct().toPlainString() : "N/A",
                s.estimatedRentalRevenueInr().toPlainString(),
                s.maintenanceExpenditureInr().toPlainString(),
                String.valueOf(s.activeWaitlistCount()),
                s.revenueAccountingDisclaimer());

        for (CategoryDemandMetric c : r.categoryDemand()) {
            writeCsvRow(writer, "CATEGORY", c.categoryName(),
                    String.valueOf(c.bookingsCount()),
                    String.valueOf(c.unitDaysRented()),
                    c.utilizationPct() != null ? c.utilizationPct().toPlainString() : "N/A",
                    c.estimatedRevenueInr().toPlainString(), "", "", "");
        }
        for (EquipmentPerformanceMetric e : r.equipmentPerformance()) {
            writeCsvRow(writer, "EQUIPMENT", e.equipmentName(),
                    String.valueOf(e.bookingsCount()),
                    String.valueOf(e.unitDaysRented()),
                    e.utilizationPct() != null ? e.utilizationPct().toPlainString() : "N/A",
                    e.estimatedRevenueInr().toPlainString(),
                    e.maintenanceCostInr().toPlainString(),
                    String.valueOf(e.waitlistCount()),
                    e.categoryName());
        }
        DemandForecastSection fc = r.forecast();
        writeCsvRow(writer, "FORECAST", fc.status(), String.valueOf(fc.observedBookings()),
                "", "", "", "", "", fc.message());
        for (DemandProjectionPoint p : fc.projections()) {
            writeCsvRow(writer, "FORECAST_WEEK", p.periodStart(), "",
                    String.valueOf(p.projectedUnitDays()), "", "", "", "",
                    "Range " + p.lowerBoundUnitDays() + ".." + p.upperBoundUnitDays() + " unit-days");
        }
        writer.flush();
    }

    private OwnerAnalyticsReport tryComputeViaPython(
            LocalDate today,
            List<InventorySnapshot> inventories,
            List<Booking> bookings,
            List<WaitlistEntry> waitlist,
            List<MaintenanceRecord> maintenance,
            Map<Long, BigDecimal> refPurchaseByEq
    ) {
        try {
            String jsonInput = serializeAnalyticsPayload(
                    today, inventories, bookings, waitlist, maintenance, refPurchaseByEq
            );
            if (!configuredServiceBaseUrl.isEmpty()) {
                OwnerAnalyticsReport remoteReport = tryRunRemotePythonService(jsonInput);
                if (remoteReport != null) {
                    return remoteReport;
                }
            }
            return tryRunLocalPythonProcess(jsonInput);
        } catch (Exception ex) {
            log.debug("Python analytics serialization failed ({}); using Java fallback.", ex.getMessage());
            return null;
        }
    }

    private OwnerAnalyticsReport tryRunRemotePythonService(String jsonInput) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(configuredServiceBaseUrl + "/analyze"))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonInput, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Internal Python analytics service returned status {}; falling back.", response.statusCode());
                return null;
            }
            return objectMapper.readValue(response.body(), OwnerAnalyticsReport.class);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Internal Python analytics service call interrupted; falling back.");
            return null;
        } catch (Exception ex) {
            log.warn("Internal Python analytics service call failed ({}); falling back.", ex.getMessage());
            return null;
        }
    }

    private String serializeAnalyticsPayload(
            LocalDate today,
            List<InventorySnapshot> inventories,
            List<Booking> bookings,
            List<WaitlistEntry> waitlist,
            List<MaintenanceRecord> maintenance,
            Map<Long, BigDecimal> refPurchaseByEq
    ) throws IOException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generatedDate", today.toString());
        payload.put("inventories", inventories.stream().map(inv -> Map.of(
                "equipmentId", inv.equipmentId(),
                "equipmentName", inv.equipmentName(),
                "categoryName", inv.categoryName(),
                "workingCapacity", inv.totalActiveQuantity(),
                "availableQuantity", inv.availableQuantity(),
                "issuedQuantity", inv.issuedQuantity()
        )).toList());
        payload.put("bookings", bookings.stream().map(b -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("bookingId", b.getId());
            row.put("equipmentId", b.getEquipment().getId());
            row.put("equipmentName", b.getEquipment().getName());
            row.put("categoryName", b.getEquipment().getCategory().getName());
            row.put("status", b.getStatus().name());
            row.put("requestedQuantity", b.getRequestedQuantity());
            row.put("rentalDays", b.getRentalDays());
            row.put("startDate", b.getStartDate().toString());
            row.put("endDate", b.getEndDate().toString());
            row.put("rentalSubtotal", b.getRentalSubtotal());
            row.put("refundableDeposit", b.getRefundableDepositSnapshot());
            row.put("referencePurchasePriceInr", refPurchaseByEq.get(b.getEquipment().getId()));
            return row;
        }).toList());
        payload.put("waitlist", waitlist.stream().map(w -> Map.of(
                "waitlistId", w.getId(),
                "equipmentId", w.getEquipment().getId(),
                "equipmentName", w.getEquipment().getName(),
                "status", w.getStatus().name(),
                "requestedQuantity", w.getRequestedQuantity()
        )).toList());
        payload.put("maintenance", maintenance.stream().map(m -> Map.of(
                "maintenanceId", m.getId(),
                "equipmentId", m.getEquipment().getId(),
                "equipmentName", m.getEquipment().getName(),
                "status", m.getStatus().name(),
                "costInr", m.getMaintenanceCost() != null ? m.getMaintenanceCost() : BigDecimal.ZERO
        )).toList());
        return objectMapper.writeValueAsString(payload);
    }

    private OwnerAnalyticsReport tryRunLocalPythonProcess(String jsonInput) {
        Path script = resolveScriptPath();
        if (script == null) {
            return null;
        }
        try {
            String pythonBin = Files.isExecutable(Path.of(configuredPythonBin)) ? configuredPythonBin : "python3";

            ProcessBuilder pb = new ProcessBuilder(pythonBin, script.toAbsolutePath().toString(), "--format", "json");
            Process proc = pb.start();
            try (OutputStream stdin = proc.getOutputStream()) {
                stdin.write(jsonInput.getBytes(StandardCharsets.UTF_8));
            }
            boolean finished = proc.waitFor(8, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                log.warn("Python analytics pipeline timed out; falling back to Java calculation.");
                return null;
            }
            if (proc.exitValue() != 0) {
                log.debug("Python analytics pipeline exited {} — using Java fallback.", proc.exitValue());
                return null;
            }
            byte[] outBytes = proc.getInputStream().readAllBytes();
            return objectMapper.readValue(outBytes, OwnerAnalyticsReport.class);
        } catch (Exception ex) {
            log.debug("Python analytics execution unavailable ({}); using Java fallback.", ex.getMessage());
            return null;
        }
    }

    private static String normalizeServiceBaseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        try {
            URI parsed = URI.create(rawUrl.trim());
            String scheme = parsed.getScheme();
            if (scheme == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || parsed.getHost() == null) {
                return "";
            }
            return parsed.toString().replaceAll("/+$", "");
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private Path resolveScriptPath() {
        List<Path> candidates = new ArrayList<>();
        if (configuredScriptPath != null && !configuredScriptPath.isBlank()) {
            candidates.add(Path.of(configuredScriptPath));
        }
        candidates.add(Path.of("analytics/protopool_analytics.py"));
        candidates.add(Path.of("../analytics/protopool_analytics.py"));
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return p.normalize();
            }
        }
        return null;
    }

    private OwnerAnalyticsReport computeJavaFallback(
            LocalDate today,
            List<InventorySnapshot> inventories,
            List<Booking> bookings,
            List<WaitlistEntry> waitlist,
            List<MaintenanceRecord> maintenance,
            Map<Long, BigDecimal> refPurchaseByEq
    ) {
        List<Booking> activeBooks = bookings.stream().filter(b -> REVENUE_STATUSES.contains(b.getStatus())).toList();
        int cancelledOrRejected = (int) bookings.stream()
                .filter(b -> b.getStatus() == BookingStatus.CANCELLED
                        || b.getStatus() == BookingStatus.REJECTED
                        || b.getStatus() == BookingStatus.EXPIRED)
                .count();

        BigDecimal estRevenue = activeBooks.stream()
                .map(Booking::getRentalSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        BigDecimal depositsHeld = bookings.stream()
                .filter(b -> b.getStatus() == BookingStatus.CONFIRMED || b.getStatus() == BookingStatus.ISSUED)
                .map(Booking::getRefundableDepositSnapshot)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        BigDecimal maintSpend = maintenance.stream()
                .map(m -> m.getMaintenanceCost() != null ? m.getMaintenanceCost() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);

        long totalCapDays = inventories.stream()
                .mapToLong(i -> Math.max(0L, i.totalActiveQuantity()) * UTILIZATION_WINDOW_DAYS)
                .sum();
        long totalUsedDays = activeBooks.stream()
                .filter(b -> UTILIZED_STATUSES.contains(b.getStatus()))
                .mapToLong(b -> (long) b.getRentalDays() * b.getRequestedQuantity())
                .sum();
        BigDecimal fleetUtil = totalCapDays > 0
                ? BigDecimal.valueOf(Math.min(100.0, (totalUsedDays * 100.0) / totalCapDays)).setScale(1, RoundingMode.HALF_UP)
                : null;

        int bookingsWithRef = 0;
        BigDecimal purchaseEquiv = BigDecimal.ZERO;
        BigDecimal rentalPaidOnRef = BigDecimal.ZERO;
        for (Booking b : activeBooks) {
            BigDecimal refPrice = refPurchaseByEq.get(b.getEquipment().getId());
            if (refPrice != null && refPrice.signum() > 0) {
                bookingsWithRef++;
                purchaseEquiv = purchaseEquiv.add(refPrice.multiply(BigDecimal.valueOf(b.getRequestedQuantity())));
                rentalPaidOnRef = rentalPaidOnRef.add(b.getRentalSubtotal());
            }
        }
        BigDecimal verifiedSavings = bookingsWithRef > 0
                ? purchaseEquiv.subtract(rentalPaidOnRef).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
                : null;

        int activeWait = (int) waitlist.stream()
                .filter(w -> w.getStatus() == WaitlistStatus.WAITING || w.getStatus() == WaitlistStatus.NOTIFIED)
                .count();
        int convertedWait = (int) waitlist.stream()
                .filter(w -> w.getStatus() == WaitlistStatus.CONVERTED)
                .count();

        AnalyticsSummary summary = new AnalyticsSummary(
                "JAVA_FALLBACK",
                inventories.size(),
                bookings.size(),
                activeBooks.size(),
                cancelledOrRejected,
                (int) totalUsedDays,
                fleetUtil,
                estRevenue,
                depositsHeld,
                maintSpend,
                activeWait,
                convertedWait,
                verifiedSavings,
                bookingsWithRef,
                "Estimated rental revenue totals rental subtotals across CONFIRMED, ISSUED, and RETURNED bookings. ProtoPool does not integrate live online payment settlement; refundable deposits are tracked separately.",
                bookingsWithRef > 0
                        ? "Computed strictly across " + bookingsWithRef + " active/completed booking(s) having DB COA purchase price references."
                        : "No DB purchase reference price recorded on current bookings; savings excluded instead of fabricating retail prices."
        );

        Map<String, List<InventorySnapshot>> invByCat = inventories.stream()
                .collect(Collectors.groupingBy(InventorySnapshot::categoryName));
        Map<String, List<Booking>> allBooksByCat = bookings.stream()
                .collect(Collectors.groupingBy(b -> b.getEquipment().getCategory().getName()));

        List<CategoryDemandMetric> categoryRows = invByCat.keySet().stream().map(cat -> {
            List<InventorySnapshot> cinv = invByCat.getOrDefault(cat, List.of());
            List<Booking> cbook = allBooksByCat.getOrDefault(cat, List.of());
            List<Booking> cact = cbook.stream().filter(b -> REVENUE_STATUSES.contains(b.getStatus())).toList();
            long ccap = cinv.stream().mapToLong(i -> Math.max(0L, i.totalActiveQuantity()) * UTILIZATION_WINDOW_DAYS).sum();
            long cused = cact.stream().filter(b -> UTILIZED_STATUSES.contains(b.getStatus()))
                    .mapToLong(b -> (long) b.getRentalDays() * b.getRequestedQuantity()).sum();
            int unitDays = (int) cact.stream().mapToLong(b -> (long) b.getRentalDays() * b.getRequestedQuantity()).sum();
            BigDecimal crev = cact.stream().map(Booking::getRentalSubtotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
            BigDecimal cutil = ccap > 0
                    ? BigDecimal.valueOf(Math.min(100.0, (cused * 100.0) / ccap)).setScale(1, RoundingMode.HALF_UP)
                    : null;
            return new CategoryDemandMetric(cat, cinv.size(), cbook.size(), unitDays, crev, cutil);
        }).sorted(Comparator.comparingInt(CategoryDemandMetric::unitDaysRented).reversed()
                .thenComparingInt(CategoryDemandMetric::bookingsCount).reversed()
                .thenComparing(CategoryDemandMetric::categoryName)).toList();

        Map<Long, List<Booking>> booksByEq = bookings.stream().collect(Collectors.groupingBy(b -> b.getEquipment().getId()));
        Map<Long, List<WaitlistEntry>> waitByEq = waitlist.stream().collect(Collectors.groupingBy(w -> w.getEquipment().getId()));
        Map<Long, List<MaintenanceRecord>> maintByEq = maintenance.stream().collect(Collectors.groupingBy(m -> m.getEquipment().getId()));

        List<EquipmentPerformanceMetric> eqRows = inventories.stream().map(inv -> {
            List<Booking> eb = booksByEq.getOrDefault(inv.equipmentId(), List.of());
            List<Booking> ea = eb.stream().filter(b -> REVENUE_STATUSES.contains(b.getStatus())).toList();
            long ecap = Math.max(0L, inv.totalActiveQuantity()) * UTILIZATION_WINDOW_DAYS;
            long eused = ea.stream().filter(b -> UTILIZED_STATUSES.contains(b.getStatus()))
                    .mapToLong(b -> (long) b.getRentalDays() * b.getRequestedQuantity()).sum();
            int eUnitDays = (int) ea.stream().mapToLong(b -> (long) b.getRentalDays() * b.getRequestedQuantity()).sum();
            int eWait = (int) waitByEq.getOrDefault(inv.equipmentId(), List.of()).stream()
                    .filter(w -> w.getStatus() == WaitlistStatus.WAITING || w.getStatus() == WaitlistStatus.NOTIFIED).count();
            BigDecimal eutil = ecap > 0
                    ? BigDecimal.valueOf(Math.min(100.0, (eused * 100.0) / ecap)).setScale(1, RoundingMode.HALF_UP)
                    : null;
            BigDecimal erev = ea.stream().map(Booking::getRentalSubtotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
            BigDecimal emaint = maintByEq.getOrDefault(inv.equipmentId(), List.of()).stream()
                    .map(m -> m.getMaintenanceCost() != null ? m.getMaintenanceCost() : BigDecimal.ZERO)
                    .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
            return new EquipmentPerformanceMetric(
                    inv.equipmentId(), inv.equipmentName(), inv.categoryName(), inv.totalActiveQuantity(),
                    eb.size(), eUnitDays, eWait, eutil, erev, emaint
            );
        }).sorted(Comparator.comparingInt(EquipmentPerformanceMetric::unitDaysRented).reversed()
                .thenComparingInt(EquipmentPerformanceMetric::waitlistCount).reversed()
                .thenComparing(EquipmentPerformanceMetric::equipmentName)).toList();

        DemandForecastSection forecast = computeForecastFallback(activeBooks);
        return new OwnerAnalyticsReport(today.toString(), summary, categoryRows, eqRows, forecast);
    }

    private DemandForecastSection computeForecastFallback(List<Booking> activeBooks) {
        TreeMap<LocalDate, List<Booking>> byWeek = new TreeMap<>();
        for (Booking b : activeBooks) {
            LocalDate weekStart = b.getStartDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            byWeek.computeIfAbsent(weekStart, ignored -> new ArrayList<>()).add(b);
        }

        List<DemandHistoryPoint> history = byWeek.entrySet().stream().map(entry -> {
            double unitDays = entry.getValue().stream().mapToDouble(b -> b.getRentalDays() * b.getRequestedQuantity()).sum();
            BigDecimal rev = entry.getValue().stream().map(Booking::getRentalSubtotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
            return new DemandHistoryPoint(entry.getKey().toString(), entry.getValue().size(), unitDays, rev);
        }).toList();

        if (history.size() < MIN_FORECAST_WEEKS || activeBooks.size() < MIN_FORECAST_BOOKINGS) {
            return new DemandForecastSection(
                    "INSUFFICIENT_DATA",
                    false,
                    "Linear Trend + 3-Week Moving Average Ensemble",
                    history.size(),
                    activeBooks.size(),
                    null,
                    "Insufficient historical booking periods for demand forecasting (" + history.size()
                            + "/" + MIN_FORECAST_WEEKS + " distinct weeks, " + activeBooks.size()
                            + "/" + MIN_FORECAST_BOOKINGS + " bookings). Displaying observed booking metrics only.",
                    history,
                    List.of()
            );
        }

        int n = history.size();
        double sumX = 0, sumY = 0, sumXX = 0, sumXY = 0;
        for (int i = 0; i < n; i++) {
            double y = history.get(i).unitDaysDemand();
            sumX += i;
            sumY += y;
            sumXX += (double) i * i;
            sumXY += i * y;
        }
        double denom = (n * sumXX) - (sumX * sumX);
        double slope = denom == 0 ? 0.0 : ((n * sumXY) - (sumX * sumY)) / denom;
        double intercept = (sumY - slope * sumX) / n;

        double sqErrSum = 0.0;
        for (int i = 0; i < n; i++) {
            double err = history.get(i).unitDaysDemand() - (slope * i + intercept);
            sqErrSum += err * err;
        }
        double stdErr = n > 2 ? Math.sqrt(sqErrSum / (n - 1)) : 0.0;

        int tail = Math.min(3, n);
        double movingAvg = 0.0;
        for (int i = n - tail; i < n; i++) movingAvg += history.get(i).unitDaysDemand();
        movingAvg /= tail;

        LocalDate lastWeek = LocalDate.parse(history.get(n - 1).periodStart());
        List<DemandProjectionPoint> projections = new ArrayList<>();
        for (int step = 1; step <= 4; step++) {
            double pred = Math.max(0.0, 0.5 * Math.max(0.0, slope * (n - 1 + step) + intercept) + 0.5 * movingAvg);
            projections.add(new DemandProjectionPoint(
                    lastWeek.plusWeeks(step).toString(),
                    round1(pred),
                    round1(Math.max(0.0, pred - stdErr)),
                    round1(pred + stdErr)
            ));
        }

        return new DemandForecastSection(
                "AVAILABLE",
                true,
                "Linear Trend + 3-Week Moving Average Ensemble",
                history.size(),
                activeBooks.size(),
                Math.round(slope * 100.0) / 100.0,
                "Forecast computed from " + history.size() + " weekly buckets (" + activeBooks.size() + " active/completed bookings).",
                history,
                projections
        );
    }

    private User requireVerifiedOwner(String email) {
        User user = userService.getUserByEmail(email);
        boolean custodianRole = user.getRole() == Role.OWNER || user.getRole() == Role.CLUB_ADMIN;
        if (!custodianRole || user.getAccountStatus() != AccountStatus.ACTIVE
                || user.getVerificationStatus() != VerificationStatus.VERIFIED) {
            throw new ForbiddenOperationException("Verified owner or club admin access required.");
        }
        return user;
    }

    private static double round1(double val) {
        return Math.round(val * 10.0) / 10.0;
    }

    private static void writeCsvRow(BufferedWriter writer, String... cols) throws IOException {
        for (int i = 0; i < cols.length; i++) {
            if (i > 0) writer.write(',');
            writer.write(escapeCsvCell(cols[i]));
        }
        writer.write('\n');
    }

    private static String escapeCsvCell(String raw) {
        if (raw == null) return "";
        String safe = raw;
        if (!safe.isEmpty()) {
            char c = safe.charAt(0);
            if (c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r') {
                safe = "'" + safe;
            }
        }
        boolean needsQuotes = safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r");
        if (!needsQuotes) return safe;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }
}
