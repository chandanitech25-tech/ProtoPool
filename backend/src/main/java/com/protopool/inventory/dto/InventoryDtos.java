package com.protopool.inventory.dto;

import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.model.InventoryMovement;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.MaintenanceRecord;
import com.protopool.inventory.model.MaintenanceStatus;
import com.protopool.inventory.model.MovementType;
import com.protopool.inventory.model.TrackingMode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Request and response DTOs for Phase 4 inventory operations.
 * User projections expose only display names (never email or password hashes).
 */
public final class InventoryDtos {

    private InventoryDtos() {
    }

    public record AddStockRequest(
            @NotNull(message = "Quantity is required")
            @Positive(message = "Added quantity must be positive")
            Integer quantity,

            @NotBlank(message = "Reason is required")
            @Size(min = 3, max = 400, message = "Reason must be between 3 and 400 characters")
            String reason,

            @PositiveOrZero(message = "Version must be zero or positive")
            Long version
    ) {
    }

    public record AdjustStockRequest(
            @NotNull(message = "Source status is required")
            InventoryStatus fromStatus,

            @NotNull(message = "Target status is required")
            InventoryStatus toStatus,

            @Positive(message = "Quantity must be positive")
            Integer quantity,

            @Positive(message = "Asset ID must be positive")
            Long assetId,

            @NotBlank(message = "Reason is required")
            @Size(min = 3, max = 400, message = "Reason must be between 3 and 400 characters")
            String reason,

            @PositiveOrZero(message = "Version must be zero or positive")
            Long version
    ) {
    }

    public record UpdateThresholdRequest(
            @NotNull(message = "Low-stock threshold is required")
            @PositiveOrZero(message = "Low-stock threshold must be zero or positive")
            Integer lowStockThreshold,

            @PositiveOrZero(message = "Version must be zero or positive")
            Long version
    ) {
    }

    public record RegisterAssetRequest(
            @Pattern(
                    regexp = "^$|^[A-Za-z0-9_-]{3,64}$",
                    message = "Asset code must be 3-64 alphanumeric, hyphen, or underscore characters"
            )
            String assetCode,

            @Size(max = 100, message = "Serial number must be at most 100 characters")
            String serialNumber,

            Condition condition,

            @Size(max = 500, message = "Notes must be at most 500 characters")
            String notes,

            Boolean allocateFromExistingStock,

            InventoryStatus initialStatus,

            @Size(max = 400, message = "Reason must be at most 400 characters")
            String reason
    ) {
    }

    public record UpdateAssetRequest(
            @Size(max = 100, message = "Serial number must be at most 100 characters")
            String serialNumber,

            @NotNull(message = "Condition is required")
            Condition condition,

            @Size(max = 500, message = "Notes must be at most 500 characters")
            String notes,

            @NotNull(message = "Asset version is required")
            @PositiveOrZero(message = "Version must be zero or positive")
            Long version
    ) {
    }

    public record CategoryBreakdown(
            int listingsCount,
            int totalActiveUnits,
            int availableUnits,
            int damagedUnits,
            int maintenanceUnits
    ) {
    }

    public record InventorySummaryResponse(
            int totalListings,
            int totalActiveUnits,
            int totalFleetUnits,
            int availableUnits,
            int reservedUnits,
            int issuedUnits,
            int damagedUnits,
            int maintenanceUnits,
            int retiredUnits,
            int lowStockListingsCount,
            Map<String, CategoryBreakdown> categoryBreakdown
    ) {
    }

    public record InventoryDetailResponse(
            InventorySnapshot stock,
            List<AssetView> assets,
            long totalMovements
    ) {
    }

    public record PagedResult<T>(
            List<T> items,
            int page,
            int size,
            int totalPages,
            long totalElements
    ) {
    }

    public record InventorySnapshot(
            Long equipmentId,
            String equipmentName,
            String categoryName,
            int totalActiveQuantity,
            int totalQuantity,
            int availableQuantity,
            int reservedQuantity,
            int issuedQuantity,
            int damagedQuantity,
            int maintenanceQuantity,
            int retiredQuantity,
            int lowStockThreshold,
            boolean lowStock,
            TrackingMode trackingMode,
            long version,
            Instant updatedAt
    ) {
        public static InventorySnapshot from(EquipmentInventory inv) {
            return new InventorySnapshot(
                    inv.getEquipmentId(),
                    inv.getEquipment().getName(),
                    inv.getEquipment().getCategory().getName(),
                    inv.getTotalActiveQuantity(),
                    inv.getTotalQuantity(),
                    inv.getAvailableQuantity(),
                    inv.getReservedQuantity(),
                    inv.getIssuedQuantity(),
                    inv.getDamagedQuantity(),
                    inv.getMaintenanceQuantity(),
                    inv.getRetiredQuantity(),
                    inv.getLowStockThreshold(),
                    inv.isLowStock(),
                    inv.getTrackingMode(),
                    inv.getVersion(),
                    inv.getUpdatedAt()
            );
        }
    }

    public record AssetView(
            Long id,
            Long equipmentId,
            String assetCode,
            String serialNumber,
            InventoryStatus status,
            Condition condition,
            String notes,
            long version,
            Instant createdAt,
            Instant updatedAt
    ) {
        public static AssetView from(EquipmentAsset asset) {
            return new AssetView(
                    asset.getId(),
                    asset.getEquipment().getId(),
                    asset.getAssetCode(),
                    asset.getSerialNumber(),
                    asset.getStatus(),
                    asset.getCondition(),
                    asset.getNotes(),
                    asset.getVersion(),
                    asset.getCreatedAt(),
                    asset.getUpdatedAt()
            );
        }
    }

    public record MovementView(
            Long id,
            Long equipmentId,
            String equipmentName,
            Long assetId,
            String assetCode,
            MovementType movementType,
            InventoryStatus previousStatus,
            InventoryStatus newStatus,
            int quantityDelta,
            int availableAfter,
            String reason,
            String performedByName,
            Instant createdAt
    ) {
        public static MovementView from(InventoryMovement movement) {
            return new MovementView(
                    movement.getId(),
                    movement.getEquipment().getId(),
                    movement.getEquipment().getName(),
                    movement.getAsset() != null ? movement.getAsset().getId() : null,
                    movement.getAsset() != null ? movement.getAsset().getAssetCode() : null,
                    movement.getMovementType(),
                    movement.getPreviousStatus(),
                    movement.getNewStatus(),
                    movement.getQuantityDelta(),
                    movement.getAvailableAfter(),
                    movement.getReason(),
                    movement.getPerformedBy().getFullName(),
                    movement.getCreatedAt()
            );
        }
    }

    public record MaintenanceView(
            Long id,
            Long equipmentId,
            String equipmentName,
            Long assetId,
            String assetCode,
            int quantity,
            InventoryStatus sourceStatus,
            MaintenanceStatus status,
            Condition equipmentCondition,
            String issueDescription,
            String resolutionNotes,
            BigDecimal maintenanceCost,
            String currency,
            String reportedByName,
            String completedByName,
            long version,
            Instant reportedAt,
            Instant startedAt,
            Instant completedAt
    ) {
        public static MaintenanceView from(MaintenanceRecord record) {
            Condition cond = record.getAsset() != null
                    ? record.getAsset().getCondition()
                    : record.getEquipment().getCondition();
            return new MaintenanceView(
                    record.getId(),
                    record.getEquipment().getId(),
                    record.getEquipment().getName(),
                    record.getAsset() != null ? record.getAsset().getId() : null,
                    record.getAsset() != null ? record.getAsset().getAssetCode() : null,
                    record.getQuantity(),
                    record.getSourceStatus(),
                    record.getStatus(),
                    cond,
                    record.getIssueDescription(),
                    record.getResolutionNotes(),
                    record.getMaintenanceCost(),
                    "INR",
                    record.getReportedBy().getFullName(),
                    record.getCompletedBy() != null ? record.getCompletedBy().getFullName() : null,
                    record.getVersion(),
                    record.getReportedAt(),
                    record.getStartedAt(),
                    record.getCompletedAt()
            );
        }
    }
}
