package com.protopool.tracking.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * DTOs for Owner Unified Asset & Equipment Tracking workspace.
 */
public final class TrackingDtos {

    private TrackingDtos() {}

    public record TrackingKpiSummary(
            int totalEquipmentListings,
            int totalSerializedAssets,
            int totalUnitsTracked,
            int availableUnits,
            int reservedUnits,
            int issuedUnits,
            int maintenanceOrDamagedUnits,
            int overdueRentalsCount,
            BigDecimal fleetUtilizationPct
    ) {}

    public record ActiveCustodyHoldView(
            Long bookingId,
            String bookingReference,
            Long equipmentId,
            String equipmentName,
            String studentName,
            int quantity,
            List<String> assignedAssetCodes,
            LocalDate startDate,
            LocalDate endDate,
            Instant issuedAt,
            boolean overdue,
            long daysOverdue
    ) {}

    public record AssetTrackingRow(
            Long assetId,
            String assetCode,
            String serialNumber,
            Long equipmentId,
            String equipmentName,
            String categoryName,
            String status,
            String currentBookingReference,
            String currentCustodianName,
            LocalDate dueEndDate,
            boolean overdue,
            int completedRentalsCount,
            int maintenanceCount,
            BigDecimal utilizationRatePct,
            Instant updatedAt
    ) {}

    public record EquipmentTrackingRow(
            Long equipmentId,
            String equipmentName,
            String categoryName,
            String trackingMode,
            int workingCapacity,
            int availableQuantity,
            int reservedQuantity,
            int issuedQuantity,
            int maintenanceUnits,
            int overdueBookingsCount,
            int totalCompletedRentals,
            BigDecimal utilizationRatePct,
            BigDecimal maintenanceCostInr
    ) {}

    public record UnifiedTimelineEvent(
            Instant timestamp,
            String source,
            String eventType,
            Long equipmentId,
            String equipmentName,
            String referenceCode,
            String actorName,
            String summary
    ) {}

    public record TrackingWorkspaceResponse(
            TrackingKpiSummary kpis,
            List<ActiveCustodyHoldView> activeCustodyHolds,
            List<EquipmentTrackingRow> equipmentRows,
            List<AssetTrackingRow> assets,
            List<UnifiedTimelineEvent> timeline
    ) {}

    public record AssetAssignmentHistoryView(
            Long assignmentId,
            Long bookingId,
            String bookingReference,
            String studentName,
            LocalDate startDate,
            LocalDate endDate,
            Instant issuedAt,
            Instant returnedAt,
            String returnCondition,
            String bookingStatus
    ) {}

    public record AssetMaintenanceHistoryView(
            Long maintenanceId,
            String status,
            String sourceStatus,
            String issueDescription,
            String resolutionNotes,
            BigDecimal costInr,
            Instant reportedAt,
            Instant completedAt
    ) {}

    public record AssetForensicDetailResponse(
            AssetTrackingRow asset,
            String conditionNotes,
            List<AssetAssignmentHistoryView> assignments,
            List<AssetMaintenanceHistoryView> maintenanceHistory,
            List<UnifiedTimelineEvent> movementTimeline
    ) {}

    public record EquipmentForensicDetailResponse(
            EquipmentTrackingRow summary,
            List<AssetTrackingRow> serializedAssets,
            List<ActiveCustodyHoldView> activeHolds,
            List<AssetMaintenanceHistoryView> maintenanceHistory,
            List<UnifiedTimelineEvent> timeline
    ) {}
}
