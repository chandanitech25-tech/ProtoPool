package com.protopool.tracking.service;

import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingAssetAssignment;
import com.protopool.booking.model.BookingReturnInspection;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.model.EquipmentCustodyEvent;
import com.protopool.booking.repository.BookingAssetAssignmentRepository;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.repository.BookingReturnInspectionRepository;
import com.protopool.booking.repository.EquipmentCustodyEventRepository;
import com.protopool.booking.service.BookingAvailabilityService;
import com.protopool.common.exception.ForbiddenOperationException;
import com.protopool.common.exception.ResourceNotFoundException;
import com.protopool.inventory.dto.InventoryDtos.InventorySnapshot;
import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.InventoryMovement;
import com.protopool.inventory.model.MaintenanceRecord;
import com.protopool.inventory.repository.EquipmentAssetRepository;
import com.protopool.inventory.repository.InventoryMovementRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.inventory.service.InventoryService;
import com.protopool.tracking.dto.TrackingDtos.ActiveCustodyHoldView;
import com.protopool.tracking.dto.TrackingDtos.AssetAssignmentHistoryView;
import com.protopool.tracking.dto.TrackingDtos.AssetForensicDetailResponse;
import com.protopool.tracking.dto.TrackingDtos.AssetMaintenanceHistoryView;
import com.protopool.tracking.dto.TrackingDtos.AssetTrackingRow;
import com.protopool.tracking.dto.TrackingDtos.EquipmentForensicDetailResponse;
import com.protopool.tracking.dto.TrackingDtos.EquipmentTrackingRow;
import com.protopool.tracking.dto.TrackingDtos.TrackingKpiSummary;
import com.protopool.tracking.dto.TrackingDtos.TrackingWorkspaceResponse;
import com.protopool.tracking.dto.TrackingDtos.UnifiedTimelineEvent;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.service.UserService;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Reuses QR custody, booking assignments, inventory movements, and maintenance records
 * to deliver unified fleet & serialized asset tracking for owners and club administrators.
 */
@Service
@Transactional(readOnly = true)
public class OwnerTrackingService {

    private static final int UTILIZATION_WINDOW_DAYS = 30;

    private final UserService userService;
    private final InventoryService inventoryService;
    private final BookingAvailabilityService availabilityService;
    private final EquipmentAssetRepository assetRepository;
    private final BookingRepository bookingRepository;
    private final BookingAssetAssignmentRepository assignmentRepository;
    private final BookingReturnInspectionRepository inspectionRepository;
    private final EquipmentCustodyEventRepository custodyEventRepository;
    private final InventoryMovementRepository movementRepository;
    private final MaintenanceRecordRepository maintenanceRepository;

    public OwnerTrackingService(
            UserService userService,
            InventoryService inventoryService,
            BookingAvailabilityService availabilityService,
            EquipmentAssetRepository assetRepository,
            BookingRepository bookingRepository,
            BookingAssetAssignmentRepository assignmentRepository,
            BookingReturnInspectionRepository inspectionRepository,
            EquipmentCustodyEventRepository custodyEventRepository,
            InventoryMovementRepository movementRepository,
            MaintenanceRecordRepository maintenanceRepository
    ) {
        this.userService = userService;
        this.inventoryService = inventoryService;
        this.availabilityService = availabilityService;
        this.assetRepository = assetRepository;
        this.bookingRepository = bookingRepository;
        this.assignmentRepository = assignmentRepository;
        this.inspectionRepository = inspectionRepository;
        this.custodyEventRepository = custodyEventRepository;
        this.movementRepository = movementRepository;
        this.maintenanceRepository = maintenanceRepository;
    }

    public TrackingWorkspaceResponse getWorkspace(String ownerEmail, String query, Long equipmentFilter) {
        User owner = requireVerifiedOwner(ownerEmail);
        LocalDate today = availabilityService.currentBusinessDate();

        List<InventorySnapshot> inventories = inventoryService.listOwnerInventories(ownerEmail, null, false);
        List<EquipmentAsset> assets = assetRepository.findByEquipmentOwnerIdOrderByEquipmentIdDescIdAsc(owner.getId());
        List<Booking> bookings = bookingRepository.findAllByOwnerIdOrderByRequestedAtDescIdDesc(owner.getId());
        List<BookingAssetAssignment> ownerAssignments = assignmentRepository.findAllByOwnerIdOrderByAssignedAtDescIdDesc(owner.getId());
        List<BookingAssetAssignment> activeAssignments = ownerAssignments.stream()
                .filter(a -> a.getReturnedAt() == null)
                .toList();
        Map<Long, List<BookingAssetAssignment>> assignmentsByAsset = ownerAssignments.stream()
                .collect(Collectors.groupingBy(a -> a.getAsset().getId()));
        List<MaintenanceRecord> maintRecords = maintenanceRepository.findAllDetailedByOwnerId(owner.getId());

        Map<Long, List<BookingAssetAssignment>> activeByBooking = activeAssignments.stream()
                .collect(Collectors.groupingBy(a -> a.getBooking().getId()));
        Map<Long, BookingAssetAssignment> activeByAsset = new HashMap<>();
        for (BookingAssetAssignment a : activeAssignments) {
            activeByAsset.putIfAbsent(a.getAsset().getId(), a);
        }

        List<ActiveCustodyHoldView> custodyHolds = new ArrayList<>();
        int overdueCount = 0;
        for (Booking b : bookings) {
            if (b.getStatus() != BookingStatus.ISSUED) continue;
            if (equipmentFilter != null && !b.getEquipment().getId().equals(equipmentFilter)) continue;
            boolean overdue = b.getEndDate().isBefore(today);
            if (overdue) overdueCount++;
            long daysOverdue = overdue ? ChronoUnit.DAYS.between(b.getEndDate(), today) : 0L;
            List<String> codes = activeByBooking.getOrDefault(b.getId(), List.of()).stream()
                    .map(a -> a.getAsset().getAssetCode())
                    .toList();
            custodyHolds.add(new ActiveCustodyHoldView(
                    b.getId(),
                    b.getBookingReference(),
                    b.getEquipment().getId(),
                    b.getEquipment().getName(),
                    b.getStudent().getFullName(),
                    b.getRequestedQuantity(),
                    codes,
                    b.getStartDate(),
                    b.getEndDate(),
                    b.getIssuedAt(),
                    overdue,
                    daysOverdue
            ));
        }

        Map<Long, List<Booking>> bookingsByEquip = bookings.stream()
                .collect(Collectors.groupingBy(b -> b.getEquipment().getId()));
        Map<Long, List<MaintenanceRecord>> maintByEquip = maintRecords.stream()
                .collect(Collectors.groupingBy(m -> m.getEquipment().getId()));

        List<EquipmentTrackingRow> equipRows = new ArrayList<>();
        int totalUnits = 0, availUnits = 0, resUnits = 0, issuedUnits = 0, maintUnits = 0;
        long totalUnitDaysUsed = 0L;
        long totalCapacityUnitDays = 0L;

        for (InventorySnapshot inv : inventories) {
            int working = inv.totalActiveQuantity();
            int broken = inv.damagedQuantity() + inv.maintenanceQuantity();
            totalUnits += inv.totalQuantity() - inv.retiredQuantity();
            availUnits += inv.availableQuantity();
            resUnits += inv.reservedQuantity();
            issuedUnits += inv.issuedQuantity();
            maintUnits += broken;

            List<Booking> eqBookings = bookingsByEquip.getOrDefault(inv.equipmentId(), List.of());
            long rentedDays = eqBookings.stream()
                    .filter(b -> b.getStatus() == BookingStatus.ISSUED || b.getStatus() == BookingStatus.RETURNED)
                    .mapToLong(b -> (long) b.getRentalDays() * b.getRequestedQuantity())
                    .sum();
            long windowCapacity = (long) Math.max(0, working) * UTILIZATION_WINDOW_DAYS;
            totalUnitDaysUsed += rentedDays;
            totalCapacityUnitDays += windowCapacity;

            BigDecimal utilPct = windowCapacity > 0
                    ? BigDecimal.valueOf(Math.min(100.0, (rentedDays * 100.0) / windowCapacity))
                    .setScale(1, RoundingMode.HALF_UP)
                    : null;

            int eqOverdue = (int) eqBookings.stream()
                    .filter(b -> b.getStatus() == BookingStatus.ISSUED && b.getEndDate().isBefore(today))
                    .count();
            int eqCompleted = (int) eqBookings.stream()
                    .filter(b -> b.getStatus() == BookingStatus.RETURNED)
                    .count();

            BigDecimal eqMaintCost = maintByEquip.getOrDefault(inv.equipmentId(), List.of()).stream()
                    .map(m -> m.getMaintenanceCost() != null ? m.getMaintenanceCost() : BigDecimal.ZERO)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(2, RoundingMode.HALF_UP);

            if (equipmentFilter == null || inv.equipmentId().equals(equipmentFilter)) {
                equipRows.add(new EquipmentTrackingRow(
                        inv.equipmentId(),
                        inv.equipmentName(),
                        inv.categoryName(),
                        inv.trackingMode().name(),
                        working,
                        inv.availableQuantity(),
                        inv.reservedQuantity(),
                        inv.issuedQuantity(),
                        broken,
                        eqOverdue,
                        eqCompleted,
                        utilPct,
                        eqMaintCost
                ));
            }
        }

        String qLower = query != null && !query.isBlank() ? query.trim().toLowerCase(Locale.ROOT) : null;
        Map<Long, List<MaintenanceRecord>> maintByAsset = maintRecords.stream()
                .filter(m -> m.getAsset() != null)
                .collect(Collectors.groupingBy(m -> m.getAsset().getId()));

        List<AssetTrackingRow> assetRows = new ArrayList<>();
        for (EquipmentAsset asset : assets) {
            if (equipmentFilter != null && !asset.getEquipment().getId().equals(equipmentFilter)) continue;
            if (qLower != null) {
                String hay = (asset.getAssetCode() + " " + (asset.getSerialNumber() != null ? asset.getSerialNumber() : "")
                        + " " + asset.getEquipment().getName()).toLowerCase(Locale.ROOT);
                if (!hay.contains(qLower)) continue;
            }
            BookingAssetAssignment active = activeByAsset.get(asset.getId());
            Booking activeBooking = active != null ? active.getBooking() : null;
            boolean assetOverdue = activeBooking != null && activeBooking.getEndDate().isBefore(today);

            List<BookingAssetAssignment> hist = assignmentsByAsset.getOrDefault(asset.getId(), List.of());
            int completedCount = (int) hist.stream().filter(h -> h.getReturnedAt() != null).count();
            long rentedDays = hist.stream()
                    .mapToLong(h -> h.getBooking().getRentalDays())
                    .sum();
            BigDecimal assetUtil = BigDecimal.valueOf(Math.min(100.0, (rentedDays * 100.0) / UTILIZATION_WINDOW_DAYS))
                    .setScale(1, RoundingMode.HALF_UP);

            assetRows.add(new AssetTrackingRow(
                    asset.getId(),
                    asset.getAssetCode(),
                    asset.getSerialNumber(),
                    asset.getEquipment().getId(),
                    asset.getEquipment().getName(),
                    asset.getEquipment().getCategory().getName(),
                    asset.getStatus().name(),
                    activeBooking != null ? activeBooking.getBookingReference() : null,
                    activeBooking != null ? activeBooking.getStudent().getFullName() : null,
                    activeBooking != null ? activeBooking.getEndDate() : null,
                    assetOverdue,
                    completedCount,
                    maintByAsset.getOrDefault(asset.getId(), List.of()).size(),
                    assetUtil,
                    asset.getUpdatedAt()
            ));
        }

        List<UnifiedTimelineEvent> timeline = buildOwnerTimeline(owner.getId(), equipmentFilter);

        BigDecimal fleetUtilPct = totalCapacityUnitDays > 0
                ? BigDecimal.valueOf(Math.min(100.0, (totalUnitDaysUsed * 100.0) / totalCapacityUnitDays))
                .setScale(1, RoundingMode.HALF_UP)
                : null;

        TrackingKpiSummary kpis = new TrackingKpiSummary(
                inventories.size(),
                assets.size(),
                totalUnits,
                availUnits,
                resUnits,
                issuedUnits,
                maintUnits,
                overdueCount,
                fleetUtilPct
        );

        return new TrackingWorkspaceResponse(kpis, custodyHolds, equipRows, assetRows, timeline);
    }

    public AssetForensicDetailResponse getAssetForensicDetail(Long assetId, String ownerEmail) {
        User owner = requireVerifiedOwner(ownerEmail);
        LocalDate today = availabilityService.currentBusinessDate();
        EquipmentAsset asset = assetRepository.findDetailedByIdAndEquipmentOwnerId(assetId, owner.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Asset not found in owner fleet: " + assetId));

        List<BookingAssetAssignment> assignments = assignmentRepository.findByAssetIdOrderByAssignedAtDescIdDesc(assetId);
        List<MaintenanceRecord> maintRecords = maintenanceRepository.findByAssetIdOrderByReportedAtDescIdDesc(assetId);
        List<InventoryMovement> movements = movementRepository.findByAssetIdOrderByCreatedAtDescIdDesc(assetId);

        BookingAssetAssignment active = assignments.stream().filter(a -> a.getReturnedAt() == null).findFirst().orElse(null);
        Booking activeBooking = active != null ? active.getBooking() : null;
        long rentedDays = assignments.stream().mapToLong(a -> a.getBooking().getRentalDays()).sum();
        BigDecimal utilPct = BigDecimal.valueOf(Math.min(100.0, (rentedDays * 100.0) / UTILIZATION_WINDOW_DAYS))
                .setScale(1, RoundingMode.HALF_UP);

        AssetTrackingRow row = new AssetTrackingRow(
                asset.getId(),
                asset.getAssetCode(),
                asset.getSerialNumber(),
                asset.getEquipment().getId(),
                asset.getEquipment().getName(),
                asset.getEquipment().getCategory().getName(),
                asset.getStatus().name(),
                activeBooking != null ? activeBooking.getBookingReference() : null,
                activeBooking != null ? activeBooking.getStudent().getFullName() : null,
                activeBooking != null ? activeBooking.getEndDate() : null,
                activeBooking != null && activeBooking.getEndDate().isBefore(today),
                (int) assignments.stream().filter(a -> a.getReturnedAt() != null).count(),
                maintRecords.size(),
                utilPct,
                asset.getUpdatedAt()
        );

        List<AssetAssignmentHistoryView> assignmentViews = assignments.stream().map(a -> {
            Booking b = a.getBooking();
            BookingReturnInspection insp = inspectionRepository.findByBookingId(b.getId()).orElse(null);
            return new AssetAssignmentHistoryView(
                    a.getId(), b.getId(), b.getBookingReference(), b.getStudent().getFullName(),
                    b.getStartDate(), b.getEndDate(), a.getAssignedAt(), a.getReturnedAt(),
                    insp != null ? insp.getOverallCondition().name() : a.getReturnCondition(),
                    b.getStatus().name()
            );
        }).toList();

        List<AssetMaintenanceHistoryView> maintViews = maintRecords.stream()
                .map(m -> new AssetMaintenanceHistoryView(
                        m.getId(), m.getStatus().name(), m.getSourceStatus().name(),
                        m.getIssueDescription(), m.getResolutionNotes(),
                        m.getMaintenanceCost(),
                        m.getReportedAt(), m.getCompletedAt()
                )).toList();

        List<UnifiedTimelineEvent> timeline = movements.stream()
                .map(mv -> new UnifiedTimelineEvent(
                        mv.getCreatedAt(),
                        "INVENTORY_MOVEMENT",
                        mv.getMovementType().name(),
                        mv.getEquipment().getId(),
                        mv.getEquipment().getName(),
                        asset.getAssetCode(),
                        mv.getPerformedBy().getFullName(),
                        mv.getPreviousStatus() + " -> " + mv.getNewStatus()
                                + (mv.getReason() != null ? ": " + mv.getReason() : "")
                )).toList();

        return new AssetForensicDetailResponse(row, asset.getNotes(), assignmentViews, maintViews, timeline);
    }

    public EquipmentForensicDetailResponse getEquipmentForensicDetail(Long equipmentId, String ownerEmail) {
        TrackingWorkspaceResponse ws = getWorkspace(ownerEmail, null, equipmentId);
        if (ws.equipmentRows().isEmpty()) {
            throw new ResourceNotFoundException("Equipment not found in owner fleet: " + equipmentId);
        }
        User owner = requireVerifiedOwner(ownerEmail);
        List<AssetMaintenanceHistoryView> maint = maintenanceRepository.findByEquipmentIdOrderByReportedAtDescIdDesc(equipmentId)
                .stream()
                .filter(m -> m.getEquipment().getOwner().getId().equals(owner.getId()))
                .map(m -> new AssetMaintenanceHistoryView(
                        m.getId(), m.getStatus().name(), m.getSourceStatus().name(),
                        m.getIssueDescription(), m.getResolutionNotes(),
                        m.getMaintenanceCost(),
                        m.getReportedAt(), m.getCompletedAt()
                )).toList();

        return new EquipmentForensicDetailResponse(
                ws.equipmentRows().get(0),
                ws.assets(),
                ws.activeCustodyHolds(),
                maint,
                ws.timeline()
        );
    }

    private List<UnifiedTimelineEvent> buildOwnerTimeline(Long ownerId, Long equipmentFilter) {
        List<UnifiedTimelineEvent> combined = new ArrayList<>();

        List<EquipmentCustodyEvent> custodyEvents = equipmentFilter != null
                ? custodyEventRepository.findByEquipmentIdOrderByCreatedAtDescIdDesc(equipmentFilter, PageRequest.of(0, 25))
                : custodyEventRepository.findRecentByOwnerId(ownerId, PageRequest.of(0, 25));

        for (EquipmentCustodyEvent ev : custodyEvents) {
            if (!ev.getBooking().getOwner().getId().equals(ownerId)) continue;
            combined.add(new UnifiedTimelineEvent(
                    ev.getCreatedAt(),
                    "QR_CUSTODY",
                    ev.getEventType().name(),
                    ev.getEquipment().getId(),
                    ev.getEquipment().getName(),
                    ev.getBooking().getBookingReference(),
                    ev.getActor().getFullName(),
                    ev.getDetails() != null ? ev.getDetails() : ev.getEventType().name()
            ));
        }

        List<InventoryMovement> movements = equipmentFilter != null
                ? movementRepository.findByEquipmentIdOrderByCreatedAtDescIdDesc(equipmentFilter, PageRequest.of(0, 25)).getContent()
                : movementRepository.findByEquipmentOwnerIdOrderByCreatedAtDescIdDesc(ownerId, PageRequest.of(0, 25)).getContent();

        for (InventoryMovement mv : movements) {
            if (!mv.getEquipment().getOwner().getId().equals(ownerId)) continue;
            combined.add(new UnifiedTimelineEvent(
                    mv.getCreatedAt(),
                    "INVENTORY_MOVEMENT",
                    mv.getMovementType().name(),
                    mv.getEquipment().getId(),
                    mv.getEquipment().getName(),
                    mv.getAsset() != null ? mv.getAsset().getAssetCode() : ("EQ-" + mv.getEquipment().getId()),
                    mv.getPerformedBy().getFullName(),
                    mv.getReason() != null ? mv.getReason() : mv.getMovementType().name()
            ));
        }

        return combined.stream()
                .sorted(Comparator.comparing(UnifiedTimelineEvent::timestamp).reversed())
                .limit(35)
                .toList();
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
}
