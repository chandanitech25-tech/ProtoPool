package com.protopool.inventory.dto;

import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.inventory.model.InventoryStatus;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Request and summary DTOs for Phase 4D equipment maintenance management.
 */
public final class MaintenanceDtos {

    public static final String CURRENCY_INR = "INR";

    private MaintenanceDtos() {
    }

    public record CreateMaintenanceRequest(
            @NotNull(message = "Equipment ID is required")
            @Positive(message = "Equipment ID must be positive")
            Long equipmentId,

            @Positive(message = "Asset ID must be positive")
            Long assetId,

            @Positive(message = "Quantity must be positive")
            Integer quantity,

            InventoryStatus sourceStatus,

            @NotBlank(message = "Issue description is required")
            @Size(min = 5, max = 1000, message = "Issue description must be between 5 and 1000 characters")
            String issueDescription,

            Condition condition,

            @Size(max = 1000, message = "Notes must be at most 1000 characters")
            String notes,

            @DecimalMin(value = "0.00", message = "Estimated repair cost cannot be negative")
            @DecimalMax(value = "9999999999.99", message = "Estimated repair cost exceeds supported maximum")
            @Digits(integer = 10, fraction = 2, message = "Estimated repair cost must have up to 2 decimal places")
            BigDecimal estimatedCost
    ) {
    }

    public record StartMaintenanceRequest(
            @DecimalMin(value = "0.00", message = "Estimated repair cost cannot be negative")
            @DecimalMax(value = "9999999999.99", message = "Estimated repair cost exceeds supported maximum")
            @Digits(integer = 10, fraction = 2, message = "Estimated repair cost must have up to 2 decimal places")
            BigDecimal estimatedCost,

            @Size(max = 1000, message = "Notes must be at most 1000 characters")
            String notes,

            @PositiveOrZero(message = "Version must be zero or positive")
            Long version
    ) {
    }

    public record UpdateMaintenanceProgressRequest(
            @Size(max = 1000, message = "Notes must be at most 1000 characters")
            String notes,

            @DecimalMin(value = "0.00", message = "Maintenance cost cannot be negative")
            @DecimalMax(value = "9999999999.99", message = "Maintenance cost exceeds supported maximum")
            @Digits(integer = 10, fraction = 2, message = "Maintenance cost must have up to 2 decimal places")
            BigDecimal maintenanceCost,

            Condition condition,

            @PositiveOrZero(message = "Version must be zero or positive")
            Long version
    ) {
    }

    public record CompleteMaintenanceRequest(
            @DecimalMin(value = "0.00", message = "Repair cost cannot be negative")
            @DecimalMax(value = "9999999999.99", message = "Repair cost exceeds supported maximum")
            @Digits(integer = 10, fraction = 2, message = "Repair cost must have up to 2 decimal places")
            BigDecimal maintenanceCost,

            @Size(max = 1000, message = "Resolution notes must be at most 1000 characters")
            String resolutionNotes,

            Condition condition,

            @PositiveOrZero(message = "Version must be zero or positive")
            Long version
    ) {
    }

    public record RetireMaintenanceRequest(
            @DecimalMin(value = "0.00", message = "Maintenance cost cannot be negative")
            @DecimalMax(value = "9999999999.99", message = "Maintenance cost exceeds supported maximum")
            @Digits(integer = 10, fraction = 2, message = "Maintenance cost must have up to 2 decimal places")
            BigDecimal maintenanceCost,

            @Size(max = 1000, message = "Resolution notes must be at most 1000 characters")
            String resolutionNotes,

            @PositiveOrZero(message = "Version must be zero or positive")
            Long version
    ) {
    }

    public record CancelMaintenanceRequest(
            @Size(max = 1000, message = "Cancellation reason must be at most 1000 characters")
            String reason,

            @PositiveOrZero(message = "Version must be zero or positive")
            Long version
    ) {
    }

    public record EquipmentMaintenanceSummary(
            Long equipmentId,
            String equipmentName,
            long totalRecords,
            long activeRecords,
            int activeUnitsInMaintenance,
            long completedCount,
            long retiredCount,
            long cancelledCount,
            BigDecimal totalCost,
            String currency
    ) {
    }

    public record MaintenanceSummaryResponse(
            long totalRecords,
            long openCount,
            long inProgressCount,
            long completedCount,
            long retiredCount,
            long cancelledCount,
            int activeUnitsInMaintenance,
            BigDecimal totalMaintenanceCost,
            String currency,
            Map<Long, EquipmentMaintenanceSummary> byEquipment
    ) {
    }
}
