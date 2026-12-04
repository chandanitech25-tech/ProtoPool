package com.protopool.booking.dto;

import com.protopool.booking.dto.BookingDtos.BookingResponse;
import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * DTOs for FIFO waitlist queue membership, in-app notifications, conversions, and owner summaries.
 */
public final class WaitlistDtos {

    private WaitlistDtos() {
    }

    public record JoinWaitlistRequest(
            @NotNull(message = "equipmentId is required")
            @Positive(message = "equipmentId must be positive")
            Long equipmentId,

            @NotNull(message = "startDate is required")
            LocalDate startDate,

            @NotNull(message = "endDate is required")
            LocalDate endDate,

            @NotNull(message = "requestedQuantity is required")
            @Min(value = 1, message = "requestedQuantity must be at least 1")
            @Max(value = 1000, message = "requestedQuantity cannot exceed 1000")
            Integer requestedQuantity
    ) {
    }

    public record WaitlistActionRequest(
            Long version
    ) {
    }

    public record WaitlistEntryResponse(
            Long id,
            Long equipmentId,
            String equipmentName,
            String categoryName,
            String equipmentLocation,
            String imageKey,
            Long ownerId,
            String ownerName,
            Long studentId,
            String studentName,
            String studentInstitution,
            LocalDate startDate,
            LocalDate endDate,
            int rentalDays,
            int requestedQuantity,
            WaitlistStatus status,
            Integer queuePosition,
            Instant joinedAt,
            Instant notifiedAt,
            Instant expiresAt,
            Instant updatedAt,
            long version
    ) {
        public static WaitlistEntryResponse from(WaitlistEntry entry, Integer queuePosition) {
            int days = (int) ChronoUnit.DAYS.between(entry.getStartDate(), entry.getEndDate());
            return new WaitlistEntryResponse(
                    entry.getId(),
                    entry.getEquipment().getId(),
                    entry.getEquipment().getName(),
                    entry.getEquipment().getCategory().getName(),
                    entry.getEquipment().getLocation(),
                    entry.getEquipment().getImageKey(),
                    entry.getEquipment().getOwner().getId(),
                    entry.getEquipment().getOwner().getFullName(),
                    entry.getStudent().getId(),
                    entry.getStudent().getFullName(),
                    entry.getStudent().getInstitutionName(),
                    entry.getStartDate(),
                    entry.getEndDate(),
                    days,
                    entry.getRequestedQuantity(),
                    entry.getStatus(),
                    queuePosition,
                    entry.getJoinedAt(),
                    entry.getNotifiedAt(),
                    entry.getExpiresAt(),
                    entry.getUpdatedAt(),
                    entry.getVersion()
            );
        }
    }

    public record WaitlistPageResponse(
            List<WaitlistEntryResponse> items,
            int page,
            int size,
            int totalPages,
            long totalElements
    ) {
    }

    public record WaitlistNotificationView(
            Long waitlistId,
            Long equipmentId,
            String equipmentName,
            String equipmentLocation,
            LocalDate startDate,
            LocalDate endDate,
            int requestedQuantity,
            WaitlistStatus status,
            Instant notifiedAt,
            Instant expiresAt,
            long remainingSeconds,
            boolean currentlyFulfillable,
            int currentlyAvailableQuantity,
            BigDecimal estimatedTotalAmount,
            String currency,
            String message
    ) {
    }

    public record WaitlistConversionResponse(
            WaitlistEntryResponse waitlistEntry,
            BookingResponse booking
    ) {
    }

    public record EquipmentWaitlistBreakdown(
            Long equipmentId,
            String equipmentName,
            long waitingCount,
            long notifiedCount,
            long convertedCount
    ) {
    }

    public record OwnerWaitlistSummaryResponse(
            long waitingCount,
            long notifiedCount,
            long convertedCount,
            long cancelledCount,
            long expiredCount,
            List<EquipmentWaitlistBreakdown> byEquipment
    ) {
    }

    public record WaitlistReconcileResponse(
            int expiredCount,
            int notifiedCount
    ) {
    }
}
