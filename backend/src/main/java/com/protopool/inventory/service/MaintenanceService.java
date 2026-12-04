package com.protopool.inventory.service;

import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.DuplicateResourceException;
import com.protopool.common.exception.ResourceNotFoundException;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.inventory.dto.InventoryDtos.MaintenanceView;
import com.protopool.inventory.dto.InventoryDtos.PagedResult;
import com.protopool.inventory.dto.MaintenanceDtos;
import com.protopool.inventory.dto.MaintenanceDtos.CancelMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CompleteMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CreateMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.EquipmentMaintenanceSummary;
import com.protopool.inventory.dto.MaintenanceDtos.MaintenanceSummaryResponse;
import com.protopool.inventory.dto.MaintenanceDtos.RetireMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.StartMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.UpdateMaintenanceProgressRequest;
import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.MaintenanceRecord;
import com.protopool.inventory.model.MaintenanceStatus;
import com.protopool.inventory.model.MovementType;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository.MaintenanceLockTarget;
import com.protopool.inventory.service.InventoryService.LockedMaintenanceContext;
import com.protopool.user.model.User;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Authoritative transactional workflow service for equipment maintenance records,
 * repair lifecycle transitions, INR cost tracking, and atomic inventory integration.
 */
@Service
@Transactional(readOnly = true)
public class MaintenanceService {

    private static final BigDecimal MAX_COST = new BigDecimal("9999999999.99");
    private static final Map<MaintenanceStatus, Set<MaintenanceStatus>> ALLOWED_TRANSITIONS;

    static {
        Map<MaintenanceStatus, Set<MaintenanceStatus>> transitions = new EnumMap<>(MaintenanceStatus.class);
        transitions.put(MaintenanceStatus.OPEN, EnumSet.of(
                MaintenanceStatus.IN_PROGRESS,
                MaintenanceStatus.COMPLETED,
                MaintenanceStatus.RETIRED,
                MaintenanceStatus.CANCELLED
        ));
        transitions.put(MaintenanceStatus.IN_PROGRESS, EnumSet.of(
                MaintenanceStatus.COMPLETED,
                MaintenanceStatus.RETIRED
        ));
        ALLOWED_TRANSITIONS = Map.copyOf(transitions);
    }

    private final MaintenanceRecordRepository maintenanceRepository;
    private final InventoryService inventoryService;

    public MaintenanceService(
            MaintenanceRecordRepository maintenanceRepository,
            InventoryService inventoryService
    ) {
        this.maintenanceRepository = maintenanceRepository;
        this.inventoryService = inventoryService;
    }

    @Transactional
    public MaintenanceView createMaintenanceRequest(String ownerEmail, CreateMaintenanceRequest request) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        InventoryStatus sourceStatus = request.sourceStatus() != null
                ? request.sourceStatus()
                : InventoryStatus.AVAILABLE;

        if (sourceStatus != InventoryStatus.AVAILABLE && sourceStatus != InventoryStatus.DAMAGED) {
            throw new BadRequestException("Maintenance can only be created from AVAILABLE or DAMAGED stock.");
        }
        if (request.assetId() != null && request.quantity() != null && request.quantity() != 1) {
            throw new BadRequestException("Serialized maintenance requests must apply to quantity 1.");
        }

        int quantity = request.assetId() != null ? 1 : (request.quantity() != null ? request.quantity() : 1);
        BigDecimal normalizedCost = normalizeCost(request.estimatedCost());
        String issue = request.issueDescription().strip();
        String initialNotes = resolveInitialNotes(request.notes(), request.condition(), request.assetId() == null);
        String movementReason = "Maintenance opened: " + truncateReason(issue);

        LockedMaintenanceContext allocation = inventoryService.lockAndMoveToMaintenance(
                request.equipmentId(),
                owner,
                sourceStatus,
                request.assetId(),
                quantity,
                request.condition(),
                movementReason
        );

        MaintenanceRecord record = new MaintenanceRecord();
        record.setEquipment(allocation.inventory().getEquipment());
        record.setAsset(allocation.asset());
        record.setReportedBy(owner);
        record.setQuantity(quantity);
        record.setSourceStatus(sourceStatus);
        record.setStatus(MaintenanceStatus.OPEN);
        record.setIssueDescription(issue);
        record.setResolutionNotes(initialNotes);
        record.setMaintenanceCost(normalizedCost);

        return MaintenanceView.from(maintenanceRepository.saveAndFlush(record));
    }

    @Transactional
    public MaintenanceView startMaintenance(Long id, String ownerEmail, StartMaintenanceRequest request) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        MaintenanceLockTarget target = requireLockTarget(id, owner.getId());

        // Canonical lock order: EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord
        inventoryService.lockForMaintenanceResolution(target.getEquipmentId(), target.getAssetId(), owner.getId());
        MaintenanceRecord record = lockRecord(id, owner.getId());

        checkVersion(record, request != null ? request.version() : null);
        validateTransition(record.getStatus(), MaintenanceStatus.IN_PROGRESS);

        record.setStatus(MaintenanceStatus.IN_PROGRESS);
        record.setStartedAt(Instant.now());
        if (request != null) {
            String notes = trimToNull(request.notes());
            if (notes != null) {
                record.setResolutionNotes(notes);
            }
            if (request.estimatedCost() != null) {
                record.setMaintenanceCost(normalizeCost(request.estimatedCost()));
            }
        }
        return MaintenanceView.from(maintenanceRepository.saveAndFlush(record));
    }

    @Transactional
    public MaintenanceView updateProgress(Long id, String ownerEmail, UpdateMaintenanceProgressRequest request) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        String notes = trimToNull(request.notes());
        if (notes == null && request.maintenanceCost() == null && request.condition() == null) {
            throw new BadRequestException("Provide progress notes, maintenance cost, or updated condition.");
        }

        MaintenanceLockTarget target = requireLockTarget(id, owner.getId());
        LockedMaintenanceContext lockCtx = inventoryService.lockForMaintenanceResolution(
                target.getEquipmentId(), target.getAssetId(), owner.getId());
        MaintenanceRecord record = lockRecord(id, owner.getId());

        checkVersion(record, request.version());
        if (record.getStatus() != MaintenanceStatus.OPEN && record.getStatus() != MaintenanceStatus.IN_PROGRESS) {
            throw new BadRequestException(
                    "Cannot update progress for maintenance record in " + record.getStatus() + " status."
            );
        }

        if (notes != null) {
            record.setResolutionNotes(notes);
        }
        if (request.maintenanceCost() != null) {
            record.setMaintenanceCost(normalizeCost(request.maintenanceCost()));
        }
        if (request.condition() != null) {
            if (lockCtx.asset() != null) {
                lockCtx.asset().setCondition(request.condition());
            } else {
                String updated = appendConditionNote(record.getResolutionNotes(), request.condition());
                record.setResolutionNotes(updated);
            }
        }
        return MaintenanceView.from(maintenanceRepository.saveAndFlush(record));
    }

    @Transactional
    public MaintenanceView completeMaintenance(Long id, String ownerEmail, CompleteMaintenanceRequest request) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        MaintenanceLockTarget target = requireLockTarget(id, owner.getId());

        // Canonical lock order: EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord
        LockedMaintenanceContext lockCtx = inventoryService.lockForMaintenanceResolution(
                target.getEquipmentId(), target.getAssetId(), owner.getId());
        MaintenanceRecord record = lockRecord(id, owner.getId());

        checkVersion(record, request != null ? request.version() : null);
        validateTransition(record.getStatus(), MaintenanceStatus.COMPLETED);

        String notes = request != null ? trimToNull(request.resolutionNotes()) : null;
        if (notes != null) {
            record.setResolutionNotes(notes);
        } else if (trimToNull(record.getResolutionNotes()) == null) {
            record.setResolutionNotes("Repair completed and verified for reuse.");
        }
        if (request != null && request.maintenanceCost() != null) {
            record.setMaintenanceCost(normalizeCost(request.maintenanceCost()));
        }

        Condition repairedCondition = request != null ? request.condition() : null;
        record.setStatus(MaintenanceStatus.COMPLETED);
        record.setCompletedBy(owner);
        record.setCompletedAt(Instant.now());

        String reason = "Maintenance #" + record.getId() + " completed: " + truncateReason(record.getResolutionNotes());
        inventoryService.finalizeMaintenanceMove(
                lockCtx,
                record.getQuantity(),
                InventoryStatus.AVAILABLE,
                repairedCondition,
                MovementType.MAINTENANCE_COMPLETE,
                owner,
                reason
        );

        return MaintenanceView.from(maintenanceRepository.saveAndFlush(record));
    }

    @Transactional
    public MaintenanceView retireFromMaintenance(Long id, String ownerEmail, RetireMaintenanceRequest request) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        MaintenanceLockTarget target = requireLockTarget(id, owner.getId());

        LockedMaintenanceContext lockCtx = inventoryService.lockForMaintenanceResolution(
                target.getEquipmentId(), target.getAssetId(), owner.getId());
        MaintenanceRecord record = lockRecord(id, owner.getId());

        checkVersion(record, request != null ? request.version() : null);
        validateTransition(record.getStatus(), MaintenanceStatus.RETIRED);

        String notes = request != null ? trimToNull(request.resolutionNotes()) : null;
        if (notes != null) {
            record.setResolutionNotes(notes);
        } else if (trimToNull(record.getResolutionNotes()) == null) {
            record.setResolutionNotes("Equipment determined beyond economical repair and retired.");
        }
        if (request != null && request.maintenanceCost() != null) {
            record.setMaintenanceCost(normalizeCost(request.maintenanceCost()));
        }

        record.setStatus(MaintenanceStatus.RETIRED);
        record.setCompletedBy(owner);
        record.setCompletedAt(Instant.now());

        String reason = "Maintenance #" + record.getId() + " retired: " + truncateReason(record.getResolutionNotes());
        inventoryService.finalizeMaintenanceMove(
                lockCtx,
                record.getQuantity(),
                InventoryStatus.RETIRED,
                null,
                MovementType.RETIRE,
                owner,
                reason
        );

        return MaintenanceView.from(maintenanceRepository.saveAndFlush(record));
    }

    @Transactional
    public MaintenanceView cancelMaintenance(Long id, String ownerEmail, CancelMaintenanceRequest request) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        MaintenanceLockTarget target = requireLockTarget(id, owner.getId());

        LockedMaintenanceContext lockCtx = inventoryService.lockForMaintenanceResolution(
                target.getEquipmentId(), target.getAssetId(), owner.getId());
        MaintenanceRecord record = lockRecord(id, owner.getId());

        checkVersion(record, request != null ? request.version() : null);
        validateTransition(record.getStatus(), MaintenanceStatus.CANCELLED);

        String cancelReason = request != null ? trimToNull(request.reason()) : null;
        if (cancelReason != null) {
            record.setResolutionNotes(cancelReason);
        } else if (trimToNull(record.getResolutionNotes()) == null) {
            record.setResolutionNotes("Maintenance request cancelled before repair started.");
        }

        record.setStatus(MaintenanceStatus.CANCELLED);
        record.setCompletedBy(owner);
        record.setCompletedAt(Instant.now());

        String movementReason = "Maintenance #" + record.getId() + " cancelled: "
                + truncateReason(record.getResolutionNotes());
        inventoryService.finalizeMaintenanceMove(
                lockCtx,
                record.getQuantity(),
                record.getSourceStatus(),
                null,
                MovementType.STOCK_ADJUST,
                owner,
                movementReason
        );

        return MaintenanceView.from(maintenanceRepository.saveAndFlush(record));
    }

    public MaintenanceView getMaintenance(Long id, String ownerEmail) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        MaintenanceRecord record = maintenanceRepository.findByIdAndEquipmentOwnerId(id, owner.getId())
                .orElseThrow(MaintenanceService::notFound);
        return MaintenanceView.from(record);
    }

    public PagedResult<MaintenanceView> listMaintenanceRequests(
            String ownerEmail,
            MaintenanceStatus status,
            Long equipmentId,
            String query,
            int page,
            int size
    ) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        validatePage(page, size);
        String pattern = query == null || query.isBlank() ? null : likePattern(query);
        Page<MaintenanceRecord> results = maintenanceRepository.searchOwnerRecords(
                owner.getId(),
                equipmentId,
                status,
                pattern,
                PageRequest.of(page, size)
        );
        return toPagedResult(results);
    }

    public PagedResult<MaintenanceView> getEquipmentMaintenanceHistory(
            Long equipmentId,
            String ownerEmail,
            MaintenanceStatus status,
            int page,
            int size
    ) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        validatePage(page, size);
        inventoryService.assertEquipmentOwned(equipmentId, owner.getId());
        Page<MaintenanceRecord> results = maintenanceRepository.searchOwnerRecords(
                owner.getId(),
                equipmentId,
                status,
                null,
                PageRequest.of(page, size)
        );
        return toPagedResult(results);
    }

    public MaintenanceSummaryResponse getMaintenanceSummary(String ownerEmail) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        List<MaintenanceRecord> records = maintenanceRepository.findAllDetailedByOwnerId(owner.getId());

        long openCount = 0;
        long inProgressCount = 0;
        long completedCount = 0;
        long retiredCount = 0;
        long cancelledCount = 0;
        int activeUnits = 0;
        BigDecimal totalCost = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        Map<Long, EquipmentMaintenanceAccumulator> byEquipment = new LinkedHashMap<>();

        for (MaintenanceRecord record : records) {
            BigDecimal recordCost = record.getMaintenanceCost() != null ? record.getMaintenanceCost() : BigDecimal.ZERO;
            totalCost = totalCost.add(recordCost);

            boolean isActive = false;
            switch (record.getStatus()) {
                case OPEN -> {
                    openCount++;
                    isActive = true;
                }
                case IN_PROGRESS -> {
                    inProgressCount++;
                    isActive = true;
                }
                case COMPLETED -> completedCount++;
                case RETIRED -> retiredCount++;
                case CANCELLED -> cancelledCount++;
            }
            if (isActive) {
                activeUnits += record.getQuantity();
            }

            Long eqId = record.getEquipment().getId();
            EquipmentMaintenanceAccumulator acc = byEquipment.computeIfAbsent(
                    eqId,
                    id -> new EquipmentMaintenanceAccumulator(eqId, record.getEquipment().getName())
            );
            acc.record(record.getStatus(), record.getQuantity(), recordCost);
        }

        Map<Long, EquipmentMaintenanceSummary> equipmentSummaries = new LinkedHashMap<>();
        byEquipment.forEach((eqId, acc) -> equipmentSummaries.put(eqId, acc.toSummary()));

        return new MaintenanceSummaryResponse(
                records.size(),
                openCount,
                inProgressCount,
                completedCount,
                retiredCount,
                cancelledCount,
                activeUnits,
                totalCost,
                MaintenanceDtos.CURRENCY_INR,
                Map.copyOf(equipmentSummaries)
        );
    }

    private MaintenanceLockTarget requireLockTarget(Long id, Long ownerId) {
        return maintenanceRepository.findLockTargetByIdAndOwnerId(id, ownerId)
                .orElseThrow(MaintenanceService::notFound);
    }

    private MaintenanceRecord lockRecord(Long id, Long ownerId) {
        return maintenanceRepository.findLockedByIdAndOwnerId(id, ownerId)
                .orElseThrow(MaintenanceService::notFound);
    }

    private void validateTransition(MaintenanceStatus from, MaintenanceStatus to) {
        Set<MaintenanceStatus> allowed = ALLOWED_TRANSITIONS.get(from);
        if (allowed == null || !allowed.contains(to)) {
            throw new BadRequestException(
                    "Invalid maintenance status transition from " + from + " to " + to + "."
            );
        }
    }

    private void checkVersion(MaintenanceRecord record, Long expectedVersion) {
        if (expectedVersion != null && record.getVersion() != expectedVersion) {
            throw new DuplicateResourceException("Maintenance record changed concurrently. Reload before saving.");
        }
    }

    private BigDecimal normalizeCost(BigDecimal cost) {
        if (cost == null) {
            return null;
        }
        if (cost.compareTo(BigDecimal.ZERO) < 0) {
            throw new BadRequestException("Maintenance cost cannot be negative.");
        }
        if (cost.compareTo(MAX_COST) > 0) {
            throw new BadRequestException("Maintenance cost exceeds supported maximum.");
        }
        return cost.setScale(2, RoundingMode.HALF_UP);
    }

    private String resolveInitialNotes(String notes, Condition condition, boolean isBulk) {
        String trimmed = trimToNull(notes);
        if (isBulk && condition != null) {
            return appendConditionNote(trimmed, condition);
        }
        return trimmed;
    }

    private String appendConditionNote(String existingNotes, Condition condition) {
        String prefix = "[Reported Condition: " + condition.name() + "]";
        if (existingNotes == null) {
            return prefix;
        }
        String combined = existingNotes + " " + prefix;
        return combined.length() > 1000 ? combined.substring(0, 1000) : combined;
    }

    private void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new BadRequestException("Invalid page or size parameter (size must be 1-100).");
        }
    }

    private PagedResult<MaintenanceView> toPagedResult(Page<MaintenanceRecord> page) {
        List<MaintenanceView> items = page.getContent().stream().map(MaintenanceView::from).toList();
        return new PagedResult<>(items, page.getNumber(), page.getSize(), page.getTotalPages(), page.getTotalElements());
    }

    private static String likePattern(String term) {
        return "%" + term.strip().toLowerCase(Locale.ROOT)
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_") + "%";
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncateReason(String text) {
        String clean = text == null ? "" : text.strip();
        return clean.length() > 300 ? clean.substring(0, 300) : clean;
    }

    /**
     * Opens maintenance record(s) under an active return inspection transaction where damaged stock
     * was transitioned into MAINTENANCE (sourceStatus=DAMAGED) without blocking safety damage reporting.
     */
    public MaintenanceRecord openDamagedReturnMaintenance(
            EquipmentListing equipment,
            List<EquipmentAsset> damagedAssets,
            int totalDamagedQty,
            User owner,
            String bookingReference,
            String damageDetails
    ) {
        if (totalDamagedQty < 1) {
            return null;
        }
        String cleanDetails = truncateReason(damageDetails != null && !damageDetails.isBlank()
                ? damageDetails
                : "Damage observed during post-rental return inspection.");
        MaintenanceRecord primary = null;

        if (damagedAssets != null && !damagedAssets.isEmpty()) {
            for (EquipmentAsset asset : damagedAssets) {
                MaintenanceRecord record = new MaintenanceRecord();
                record.setEquipment(equipment);
                record.setAsset(asset);
                record.setReportedBy(owner);
                record.setQuantity(1);
                record.setSourceStatus(InventoryStatus.DAMAGED);
                record.setStatus(MaintenanceStatus.OPEN);
                record.setIssueDescription("Return inspection damage (" + bookingReference + "): " + cleanDetails);
                record.setResolutionNotes("Auto-created from return inspection for asset " + asset.getAssetCode() + ".");
                MaintenanceRecord saved = maintenanceRepository.saveAndFlush(record);
                if (primary == null) {
                    primary = saved;
                }
            }
            int remainingBulk = totalDamagedQty - damagedAssets.size();
            if (remainingBulk > 0) {
                MaintenanceRecord bulkRecord = new MaintenanceRecord();
                bulkRecord.setEquipment(equipment);
                bulkRecord.setAsset(null);
                bulkRecord.setReportedBy(owner);
                bulkRecord.setQuantity(remainingBulk);
                bulkRecord.setSourceStatus(InventoryStatus.DAMAGED);
                bulkRecord.setStatus(MaintenanceStatus.OPEN);
                bulkRecord.setIssueDescription("Return inspection damage (" + bookingReference + "): " + cleanDetails);
                bulkRecord.setResolutionNotes("Auto-created from return inspection for " + remainingBulk + " unit(s).");
                maintenanceRepository.saveAndFlush(bulkRecord);
            }
            return primary;
        }

        MaintenanceRecord record = new MaintenanceRecord();
        record.setEquipment(equipment);
        record.setAsset(null);
        record.setReportedBy(owner);
        record.setQuantity(totalDamagedQty);
        record.setSourceStatus(InventoryStatus.DAMAGED);
        record.setStatus(MaintenanceStatus.OPEN);
        record.setIssueDescription("Return inspection damage (" + bookingReference + "): " + cleanDetails);
        record.setResolutionNotes("Auto-created from return inspection.");
        return maintenanceRepository.saveAndFlush(record);
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Maintenance record not found.");
    }

    private static final class EquipmentMaintenanceAccumulator {
        private final Long equipmentId;
        private final String equipmentName;
        private long totalRecords;
        private long activeRecords;
        private int activeUnitsInMaintenance;
        private long completedCount;
        private long retiredCount;
        private long cancelledCount;
        private BigDecimal totalCost = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        private EquipmentMaintenanceAccumulator(Long equipmentId, String equipmentName) {
            this.equipmentId = equipmentId;
            this.equipmentName = equipmentName;
        }

        private void record(MaintenanceStatus status, int quantity, BigDecimal cost) {
            totalRecords++;
            totalCost = totalCost.add(cost);
            switch (status) {
                case OPEN, IN_PROGRESS -> {
                    activeRecords++;
                    activeUnitsInMaintenance += quantity;
                }
                case COMPLETED -> completedCount++;
                case RETIRED -> retiredCount++;
                case CANCELLED -> cancelledCount++;
            }
        }

        private EquipmentMaintenanceSummary toSummary() {
            return new EquipmentMaintenanceSummary(
                    equipmentId,
                    equipmentName,
                    totalRecords,
                    activeRecords,
                    activeUnitsInMaintenance,
                    completedCount,
                    retiredCount,
                    cancelledCount,
                    totalCost,
                    MaintenanceDtos.CURRENCY_INR
            );
        }
    }
}
