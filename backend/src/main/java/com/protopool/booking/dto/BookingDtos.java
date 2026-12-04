package com.protopool.booking.dto;

import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingItem;
import com.protopool.booking.model.BookingStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Rental booking, availability, quotation, and summary DTOs.
 */
public final class BookingDtos {

    public static final String CURRENCY_INR = "INR";

    private BookingDtos() {
    }

    public record CreateBookingRequest(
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
            Integer requestedQuantity,

            @Size(max = 600, message = "purposeNotes must not exceed 600 characters")
            String purposeNotes
    ) {
    }

    public record BookingItemView(
            Long id,
            Long equipmentId,
            String equipmentName,
            Long assetId,
            int quantity,
            BigDecimal dailyRateSnapshot,
            BigDecimal depositSnapshot,
            BigDecimal lineSubtotal
    ) {
        public static BookingItemView from(BookingItem item) {
            return new BookingItemView(
                    item.getId(),
                    item.getEquipment().getId(),
                    item.getEquipment().getName(),
                    item.getAsset() == null ? null : item.getAsset().getId(),
                    item.getQuantity(),
                    item.getDailyRateSnapshot(),
                    item.getDepositSnapshot(),
                    item.getLineSubtotal()
            );
        }
    }

    public record BookingResponse(
            Long id,
            String bookingReference,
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
            int requestedQuantity,
            LocalDate startDate,
            LocalDate endDate,
            int rentalDays,
            BookingStatus status,
            BigDecimal dailyRateSnapshot,
            BigDecimal rentalSubtotal,
            BigDecimal refundableDepositSnapshot,
            BigDecimal totalEstimatedAmount,
            String currency,
            String purposeNotes,
            String cancellationReason,
            Instant requestedAt,
            Instant approvedAt,
            Instant expiresAt,
            Instant issuedAt,
            Instant returnedAt,
            long version,
            List<BookingItemView> items
    ) {
        public static BookingResponse from(Booking booking, List<BookingItem> items) {
            return new BookingResponse(
                    booking.getId(),
                    booking.getBookingReference(),
                    booking.getEquipment().getId(),
                    booking.getEquipment().getName(),
                    booking.getEquipment().getCategory().getName(),
                    booking.getEquipment().getLocation(),
                    booking.getEquipment().getImageKey(),
                    booking.getOwner().getId(),
                    booking.getOwner().getFullName(),
                    booking.getStudent().getId(),
                    booking.getStudent().getFullName(),
                    booking.getStudent().getInstitutionName(),
                    booking.getRequestedQuantity(),
                    booking.getStartDate(),
                    booking.getEndDate(),
                    booking.getRentalDays(),
                    booking.getStatus(),
                    booking.getDailyRateSnapshot(),
                    booking.getRentalSubtotal(),
                    booking.getRefundableDepositSnapshot(),
                    booking.getTotalEstimatedAmount(),
                    CURRENCY_INR,
                    booking.getPurposeNotes(),
                    booking.getCancellationReason(),
                    booking.getRequestedAt(),
                    booking.getApprovedAt(),
                    booking.getExpiresAt(),
                    booking.getIssuedAt(),
                    booking.getReturnedAt(),
                    booking.getVersion(),
                    items.stream().map(BookingItemView::from).toList()
            );
        }
    }

    public record BookingPageResponse(
            List<BookingResponse> items,
            int page,
            int size,
            int totalPages,
            long totalElements
    ) {
    }

    public record OwnerBookingSummaryResponse(
            long totalBookings,
            long pendingCount,
            long confirmedCount,
            long issuedCount,
            long returnedCount,
            long cancelledCount,
            long rejectedCount,
            long expiredCount,
            BigDecimal pendingEstimatedTotal,
            BigDecimal activeCommittedTotal
    ) {
    }

    public record AvailabilityResponse(
            Long equipmentId,
            String equipmentName,
            String timezone,
            LocalDate startDate,
            LocalDate endDate,
            int rentalDays,
            int requestedQuantity,
            int workingCapacity,
            int damagedQuantity,
            int maintenanceQuantity,
            int retiredQuantity,
            int peakConcurrentReservedQuantity,
            int overdueIssuedQuantity,
            int untrackedIssuedQuantity,
            int availableQuantity,
            boolean fulfillable,
            int overlappingConfirmedCount,
            int overlappingIssuedCount
    ) {
    }

    public record RentalQuoteResponse(
            Long equipmentId,
            String equipmentName,
            String timezone,
            LocalDate startDate,
            LocalDate endDate,
            int rentalDays,
            int quantity,
            BigDecimal dailyRate,
            BigDecimal rentalSubtotal,
            BigDecimal unitDeposit,
            BigDecimal refundableDeposit,
            BigDecimal totalEstimatedAmount,
            String currency,
            int availableQuantity,
            boolean fulfillable
    ) {
    }
}
