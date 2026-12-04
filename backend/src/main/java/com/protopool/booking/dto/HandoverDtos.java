package com.protopool.booking.dto;

import com.protopool.booking.dto.BookingDtos.BookingResponse;
import com.protopool.booking.model.BookingAssetAssignment;
import com.protopool.booking.model.BookingHandoverToken;
import com.protopool.booking.model.BookingReturnInspection;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.model.CustodyEventType;
import com.protopool.booking.model.EquipmentCustodyEvent;
import com.protopool.booking.model.HandoverTokenPurpose;
import com.protopool.booking.model.HandoverTokenStatus;
import com.protopool.booking.model.ReturnCondition;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.TrackingMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

/**
 * DTOs for Phase 5G QR token verification, equipment issue/return, inspection, and custody trails.
 */
public final class HandoverDtos {

    private HandoverDtos() {
    }

    public record HandoverTokenResponse(
            Long bookingId,
            String bookingReference,
            HandoverTokenPurpose purpose,
            String token,
            String tokenHint,
            Instant issuedAt,
            Instant expiresAt,
            long remainingSeconds,
            String qrPngDataUrl
    ) {
    }

    public record HandoverTokenSummary(
            HandoverTokenPurpose purpose,
            HandoverTokenStatus status,
            String tokenHint,
            Instant issuedAt,
            Instant expiresAt,
            Instant consumedAt
    ) {
        public static HandoverTokenSummary from(BookingHandoverToken t) {
            return new HandoverTokenSummary(
                    t.getPurpose(),
                    t.getStatus(),
                    t.getTokenHint(),
                    t.getIssuedAt(),
                    t.getExpiresAt(),
                    t.getConsumedAt()
            );
        }
    }

    public record VerifyHandoverTokenRequest(
            @NotBlank(message = "Verification token is required.")
            @Size(max = 128, message = "Token format is invalid.")
            String token,

            HandoverTokenPurpose expectedPurpose
    ) {
    }

    public record EligibleAssetOption(
            Long assetId,
            String assetCode,
            String serialNumber,
            Condition condition,
            String notes,
            InventoryStatus status
    ) {
    }

    public record AssignedAssetView(
            Long assignmentId,
            Long assetId,
            String assetCode,
            String serialNumber,
            Instant assignedAt,
            Instant returnedAt,
            InventoryStatus returnStatus,
            String returnCondition,
            String inspectionNotes
    ) {
        public static AssignedAssetView from(BookingAssetAssignment a) {
            return new AssignedAssetView(
                    a.getId(),
                    a.getAsset().getId(),
                    a.getAsset().getAssetCode(),
                    a.getAsset().getSerialNumber(),
                    a.getAssignedAt(),
                    a.getReturnedAt(),
                    a.getReturnStatus(),
                    a.getReturnCondition(),
                    a.getInspectionNotes()
            );
        }
    }

    public record ReturnInspectionView(
            Long inspectionId,
            int returnedQuantity,
            int goodQuantity,
            int damagedQuantity,
            int maintenanceQuantity,
            ReturnCondition overallCondition,
            InventoryStatus targetInventoryStatus,
            String inspectionNotes,
            String damageDetails,
            Long maintenanceRecordId,
            String inspectedByName,
            Instant inspectedAt
    ) {
        public static ReturnInspectionView from(BookingReturnInspection i) {
            return new ReturnInspectionView(
                    i.getId(),
                    i.getReturnedQuantity(),
                    i.getGoodQuantity(),
                    i.getDamagedQuantity(),
                    i.getMaintenanceQuantity(),
                    i.getOverallCondition(),
                    i.getTargetInventoryStatus(),
                    i.getInspectionNotes(),
                    i.getDamageDetails(),
                    i.getMaintenanceRecord() != null ? i.getMaintenanceRecord().getId() : null,
                    i.getInspectedBy().getFullName(),
                    i.getInspectedAt()
            );
        }
    }

    public record CustodyEventView(
            Long id,
            CustodyEventType eventType,
            BookingStatus previousBookingStatus,
            BookingStatus newBookingStatus,
            int quantity,
            String details,
            String actorName,
            Instant createdAt
    ) {
        public static CustodyEventView from(EquipmentCustodyEvent e) {
            return new CustodyEventView(
                    e.getId(),
                    e.getEventType(),
                    e.getPreviousBookingStatus(),
                    e.getNewBookingStatus(),
                    e.getQuantity(),
                    e.getDetails(),
                    e.getActor().getFullName(),
                    e.getCreatedAt()
            );
        }
    }

    public record VerifiedHandoverPreviewResponse(
            HandoverTokenPurpose tokenPurpose,
            String tokenHint,
            Instant tokenExpiresAt,
            BookingResponse booking,
            TrackingMode trackingMode,
            boolean overdue,
            long daysOverdue,
            List<EligibleAssetOption> eligibleAssets,
            List<AssignedAssetView> assignedAssets
    ) {
    }

    public record IssueBookingRequest(
            @NotBlank(message = "Pickup verification token is required.")
            @Size(max = 128, message = "Token format is invalid.")
            String token,

            List<Long> assetIds,

            @Size(max = 500, message = "Handover notes cannot exceed 500 characters.")
            String notes,

            Long version
    ) {
    }

    public record AssetReturnDecisionRequest(
            @NotNull(message = "assetId is required.")
            Long assetId,

            boolean damaged,

            Condition condition,

            @Size(max = 400, message = "Asset notes cannot exceed 400 characters.")
            String notes
    ) {
    }

    public record ReturnBookingRequest(
            @NotBlank(message = "Return verification token is required.")
            @Size(max = 128, message = "Token format is invalid.")
            String token,

            @NotNull(message = "Return condition is required.")
            ReturnCondition condition,

            @Min(value = 0, message = "damagedQuantity cannot be negative.")
            Integer damagedQuantity,

            @NotBlank(message = "Inspection notes are required.")
            @Size(min = 3, max = 1000, message = "Inspection notes must be between 3 and 1000 characters.")
            String inspectionNotes,

            @Size(max = 1000, message = "Damage details cannot exceed 1000 characters.")
            String damageDetails,

            Boolean createMaintenanceTicket,

            @Valid
            List<AssetReturnDecisionRequest> assetOutcomes,

            Long version
    ) {
    }

    public record CustodyDetailResponse(
            BookingResponse booking,
            boolean overdue,
            long daysOverdue,
            TrackingMode trackingMode,
            HandoverTokenSummary latestPickupToken,
            HandoverTokenSummary latestReturnToken,
            List<AssignedAssetView> assignedAssets,
            ReturnInspectionView returnInspection,
            List<CustodyEventView> custodyEvents
    ) {
    }

    public record OverdueRentalSummary(
            Long bookingId,
            String bookingReference,
            Long equipmentId,
            String equipmentName,
            Long studentId,
            String studentName,
            String studentInstitution,
            int requestedQuantity,
            java.time.LocalDate startDate,
            java.time.LocalDate endDate,
            long daysOverdue,
            Instant issuedAt,
            List<String> assignedAssetCodes
    ) {
    }

    public record HandoverWorkspaceCounts(
            int upcomingPickupsCount,
            int activeIssuedCount,
            int overdueCount,
            int returnedCount
    ) {
    }

    public record OwnerHandoverWorkspaceResponse(
            HandoverWorkspaceCounts counts,
            List<BookingResponse> upcomingPickups,
            List<BookingResponse> activeIssued,
            List<OverdueRentalSummary> overdueRentals,
            List<BookingResponse> recentReturned,
            List<CustodyEventView> recentCustodyEvents
    ) {
    }
}
