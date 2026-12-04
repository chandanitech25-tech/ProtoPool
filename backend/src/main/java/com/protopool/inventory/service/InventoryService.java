package com.protopool.inventory.service;

import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.repository.BookingAssetAssignmentRepository;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.booking.service.AvailabilityCalculator;
import com.protopool.booking.service.AvailabilityCalculator.IntervalDemand;
import com.protopool.booking.service.EquipmentAvailabilityChangedEvent;
import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.DuplicateResourceException;
import com.protopool.common.exception.ForbiddenOperationException;
import com.protopool.common.exception.ResourceNotFoundException;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentListing.Condition;
import com.protopool.inventory.dto.InventoryDtos.AddStockRequest;
import com.protopool.inventory.dto.InventoryDtos.AdjustStockRequest;
import com.protopool.inventory.dto.InventoryDtos.AssetView;
import com.protopool.inventory.dto.InventoryDtos.CategoryBreakdown;
import com.protopool.inventory.dto.InventoryDtos.InventoryDetailResponse;
import com.protopool.inventory.dto.InventoryDtos.InventorySnapshot;
import com.protopool.inventory.dto.InventoryDtos.InventorySummaryResponse;
import com.protopool.inventory.dto.InventoryDtos.MovementView;
import com.protopool.inventory.dto.InventoryDtos.PagedResult;
import com.protopool.inventory.dto.InventoryDtos.RegisterAssetRequest;
import com.protopool.inventory.dto.InventoryDtos.UpdateAssetRequest;
import com.protopool.inventory.dto.InventoryDtos.UpdateThresholdRequest;
import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.EquipmentInventory;
import com.protopool.inventory.model.InventoryMovement;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.MaintenanceStatus;
import com.protopool.inventory.model.MovementType;
import com.protopool.inventory.model.TrackingMode;
import com.protopool.inventory.repository.EquipmentAssetRepository;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.repository.InventoryMovementRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.user.model.User;
import com.protopool.user.service.UserService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Authoritative transactional inventory and serialized asset service.
 * Enforces verified owner/club isolation, state transition rules, pessimistic & optimistic locking,
 * and append-only audit movements.
 */
@Service
@Transactional(readOnly = true)
public class InventoryService {

    private static final Map<InventoryStatus, Set<InventoryStatus>> ALLOWED_TRANSITIONS;
    private static final Set<MaintenanceStatus> ACTIVE_MAINTENANCE_STATUSES =
            EnumSet.of(MaintenanceStatus.OPEN, MaintenanceStatus.IN_PROGRESS);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

    static {
        Map<InventoryStatus, Set<InventoryStatus>> transitions = new EnumMap<>(InventoryStatus.class);
        transitions.put(InventoryStatus.AVAILABLE, EnumSet.of(
                InventoryStatus.DAMAGED, InventoryStatus.MAINTENANCE, InventoryStatus.RETIRED));
        transitions.put(InventoryStatus.DAMAGED, EnumSet.of(
                InventoryStatus.AVAILABLE, InventoryStatus.MAINTENANCE, InventoryStatus.RETIRED));
        transitions.put(InventoryStatus.MAINTENANCE, EnumSet.of(
                InventoryStatus.AVAILABLE, InventoryStatus.DAMAGED, InventoryStatus.RETIRED));
        ALLOWED_TRANSITIONS = Map.copyOf(transitions);
    }

    private final EquipmentInventoryRepository inventoryRepository;
    private final EquipmentAssetRepository assetRepository;
    private final InventoryMovementRepository movementRepository;
    private final MaintenanceRecordRepository maintenanceRecordRepository;
    private final BookingRepository bookingRepository;
    private final BookingAssetAssignmentRepository assignmentRepository;
    private final Clock bookingClock;
    private final ApplicationEventPublisher eventPublisher;
    private final UserService userService;
    private final EntityManager entityManager;

    public InventoryService(
            EquipmentInventoryRepository inventoryRepository,
            EquipmentAssetRepository assetRepository,
            InventoryMovementRepository movementRepository,
            MaintenanceRecordRepository maintenanceRecordRepository,
            BookingRepository bookingRepository,
            BookingAssetAssignmentRepository assignmentRepository,
            Clock bookingClock,
            ApplicationEventPublisher eventPublisher,
            UserService userService,
            EntityManager entityManager
    ) {
        this.inventoryRepository = inventoryRepository;
        this.assetRepository = assetRepository;
        this.movementRepository = movementRepository;
        this.maintenanceRecordRepository = maintenanceRecordRepository;
        this.bookingRepository = bookingRepository;
        this.assignmentRepository = assignmentRepository;
        this.bookingClock = bookingClock;
        this.eventPublisher = eventPublisher;
        this.userService = userService;
        this.entityManager = entityManager;
    }

    @Transactional
    public EquipmentInventory initializeForListing(
            EquipmentListing listing,
            int initialAvailableQuantity,
            User actor,
            String reason
    ) {
        if (initialAvailableQuantity < 1) {
            throw new BadRequestException("Initial inventory quantity must be at least 1.");
        }
        return inventoryRepository.findById(listing.getId()).orElseGet(() -> {
            EquipmentInventory inv = new EquipmentInventory();
            inv.setEquipment(listing);
            inv.setAvailableQuantity(initialAvailableQuantity);
            inv.setLowStockThreshold(1);
            inv.setTrackingMode(TrackingMode.BULK);
            EquipmentInventory saved = inventoryRepository.saveAndFlush(inv);

            listing.syncAvailableStock(initialAvailableQuantity);
            recordMovement(
                    listing,
                    null,
                    MovementType.INITIALIZE,
                    null,
                    InventoryStatus.AVAILABLE,
                    initialAvailableQuantity,
                    saved.getAvailableQuantity(),
                    reason != null && !reason.isBlank() ? reason : "Initial equipment inventory",
                    actor
            );
            return saved;
        });
    }

    @Transactional
    public void syncBulkAvailableFromListingEdit(
            EquipmentListing listing,
            int targetAvailable,
            User actor
    ) {
        if (targetAvailable < 1) {
            throw new BadRequestException("Listing quantity must be at least 1.");
        }
        EquipmentInventory inv = inventoryRepository.findLockedForOwner(listing.getId(), actor.getId())
                .orElseGet(() -> initializeForListing(listing, listing.getQuantity(), actor, "Backfilled inventory"));

        if (inv.getTrackingMode() == TrackingMode.SERIALIZED) {
            throw new BadRequestException("Listing uses SERIALIZED tracking; manage units via inventory endpoints.");
        }

        int delta = targetAvailable - inv.getAvailableQuantity();
        if (delta == 0) {
            return;
        }

        long trackedAvailableAssets = assetRepository.countByEquipmentIdAndStatus(
                listing.getId(), InventoryStatus.AVAILABLE);
        if (targetAvailable < trackedAvailableAssets) {
            throw new BadRequestException(
                    "Available quantity cannot be lower than registered AVAILABLE serialized assets ("
                            + trackedAvailableAssets + ")."
            );
        }
        if (delta < 0) {
            assertNoConfirmedBookingShortfall(
                    inv, targetAvailable + inv.getReservedQuantity() + inv.getIssuedQuantity());
        }

        inv.setAvailableQuantity(targetAvailable);
        listing.syncAvailableStock(targetAvailable);
        inventoryRepository.save(inv);

        recordMovement(
                listing,
                null,
                delta > 0 ? MovementType.STOCK_ADD : MovementType.STOCK_ADJUST,
                InventoryStatus.AVAILABLE,
                InventoryStatus.AVAILABLE,
                delta,
                inv.getAvailableQuantity(),
                "Listing quantity updated via equipment editor",
                actor
        );
        if (delta > 0) {
            eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(listing.getId()));
        }
    }

    public int resolveMarketplaceAvailableQuantity(Long equipmentId, int fallbackQuantity) {
        return inventoryRepository.findById(equipmentId)
                .map(EquipmentInventory::getAvailableQuantity)
                .orElse(fallbackQuantity);
    }

    public Map<Long, Integer> resolveAvailableQuantitiesForOwner(Long ownerId) {
        Map<Long, Integer> map = new HashMap<>();
        for (EquipmentInventory inv : inventoryRepository.findAllByOwnerId(ownerId)) {
            map.put(inv.getEquipmentId(), inv.getAvailableQuantity());
        }
        return map;
    }

    public Map<Long, Integer> resolveAvailableQuantities(List<Long> equipmentIds) {
        if (equipmentIds == null || equipmentIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Integer> map = new HashMap<>();
        for (EquipmentInventory inv : inventoryRepository.findByEquipmentIdIn(equipmentIds)) {
            map.put(inv.getEquipmentId(), inv.getAvailableQuantity());
        }
        return map;
    }

    public void assertCanActivateListing(Long equipmentId) {
        inventoryRepository.findById(equipmentId).ifPresent(inv -> {
            if (inv.getAvailableQuantity() <= 0) {
                throw new BadRequestException("Cannot activate listing when available stock is 0.");
            }
        });
    }

    public InventorySummaryResponse getSummary(String ownerEmail) {
        User owner = requireCustodian(ownerEmail);
        List<EquipmentInventory> rows = inventoryRepository.findAllByOwnerId(owner.getId());

        int totalActive = 0;
        int totalFleet = 0;
        int available = 0;
        int reserved = 0;
        int issued = 0;
        int damaged = 0;
        int maintenance = 0;
        int retired = 0;
        int lowStockCount = 0;

        Map<String, CategoryBreakdown> byCategory = new LinkedHashMap<>();

        for (EquipmentInventory inv : rows) {
            int active = inv.getTotalActiveQuantity();
            totalActive += active;
            totalFleet += inv.getTotalQuantity();
            available += inv.getAvailableQuantity();
            reserved += inv.getReservedQuantity();
            issued += inv.getIssuedQuantity();
            damaged += inv.getDamagedQuantity();
            maintenance += inv.getMaintenanceQuantity();
            retired += inv.getRetiredQuantity();
            if (inv.isLowStock()) {
                lowStockCount++;
            }

            String categoryName = inv.getEquipment().getCategory().getName();
            byCategory.merge(
                    categoryName,
                    new CategoryBreakdown(1, active, inv.getAvailableQuantity(),
                            inv.getDamagedQuantity(), inv.getMaintenanceQuantity()),
                    (a, b) -> new CategoryBreakdown(
                            a.listingsCount() + b.listingsCount(),
                            a.totalActiveUnits() + b.totalActiveUnits(),
                            a.availableUnits() + b.availableUnits(),
                            a.damagedUnits() + b.damagedUnits(),
                            a.maintenanceUnits() + b.maintenanceUnits()
                    )
            );
        }

        return new InventorySummaryResponse(
                rows.size(),
                totalActive,
                totalFleet,
                available,
                reserved,
                issued,
                damaged,
                maintenance,
                retired,
                lowStockCount,
                Map.copyOf(byCategory)
        );
    }

    public List<InventorySnapshot> listOwnerInventories(String ownerEmail, String query, boolean lowStockOnly) {
        User owner = requireCustodian(ownerEmail);
        String filter = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);

        List<EquipmentInventory> rows = lowStockOnly
                ? inventoryRepository.findLowStockByOwnerId(owner.getId())
                : inventoryRepository.findAllByOwnerId(owner.getId());

        return rows.stream()
                .filter(inv -> filter.isEmpty() || matchesEquipmentFilter(inv, filter))
                .map(InventorySnapshot::from)
                .toList();
    }

    public List<InventorySnapshot> listLowStock(String ownerEmail) {
        User owner = requireCustodian(ownerEmail);
        return inventoryRepository.findLowStockByOwnerId(owner.getId())
                .stream()
                .map(InventorySnapshot::from)
                .toList();
    }

    public InventoryDetailResponse getInventoryDetail(Long equipmentId, String ownerEmail) {
        User owner = requireCustodian(ownerEmail);
        EquipmentInventory inv = inventoryRepository.findByEquipmentIdAndEquipmentOwnerId(equipmentId, owner.getId())
                .orElseThrow(InventoryService::notFound);

        List<AssetView> assets = assetRepository.findByEquipmentIdOrderByIdAsc(equipmentId)
                .stream()
                .map(AssetView::from)
                .toList();
        long movementCount = movementRepository.countByEquipmentId(equipmentId);

        return new InventoryDetailResponse(InventorySnapshot.from(inv), assets, movementCount);
    }

    @Transactional
    public InventorySnapshot addStock(Long equipmentId, String ownerEmail, AddStockRequest request) {
        User owner = requireCustodian(ownerEmail);
        EquipmentInventory inv = lockOwnedInventory(equipmentId, owner.getId());
        checkVersion(inv, request.version());

        if (inv.getTrackingMode() == TrackingMode.SERIALIZED) {
            throw new BadRequestException("Listing is in SERIALIZED mode; register individual assets instead.");
        }

        int updatedAvailable;
        try {
            updatedAvailable = Math.addExact(inv.getAvailableQuantity(), request.quantity());
        } catch (ArithmeticException ex) {
            throw new BadRequestException("Stock quantity exceeds supported maximum.");
        }

        inv.setAvailableQuantity(updatedAvailable);
        inv.getEquipment().syncAvailableStock(updatedAvailable);
        EquipmentInventory saved = inventoryRepository.saveAndFlush(inv);

        recordMovement(
                inv.getEquipment(),
                null,
                MovementType.STOCK_ADD,
                InventoryStatus.AVAILABLE,
                InventoryStatus.AVAILABLE,
                request.quantity(),
                saved.getAvailableQuantity(),
                request.reason().strip(),
                owner
        );
        eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(equipmentId));

        return InventorySnapshot.from(saved);
    }

    @Transactional
    public InventorySnapshot adjustStock(Long equipmentId, String ownerEmail, AdjustStockRequest request) {
        User owner = requireCustodian(ownerEmail);
        EquipmentInventory inv = lockOwnedInventory(equipmentId, owner.getId());
        checkVersion(inv, request.version());

        InventoryStatus from = request.fromStatus();
        InventoryStatus to = request.toStatus();
        validateTransition(from, to);

        if (request.assetId() != null) {
            return adjustSingleSerializedAsset(inv, request.assetId(), owner, from, to, request.reason().strip());
        }

        if (inv.getTrackingMode() == TrackingMode.SERIALIZED) {
            throw new BadRequestException("Listing uses SERIALIZED mode; provide assetId for state transitions.");
        }
        if (request.quantity() == null || request.quantity() < 1) {
            throw new BadRequestException("Quantity must be at least 1 for bulk stock transitions.");
        }

        int qty = request.quantity();
        long serializedInSource = assetRepository.countByEquipmentIdAndStatus(equipmentId, from);
        long unserializedAvailable = (long) countInBucket(inv, from) - serializedInSource;
        if (from == InventoryStatus.MAINTENANCE) {
            long activeBulkMaintenance = maintenanceRecordRepository
                    .sumBulkQuantityByEquipmentIdAndStatusIn(equipmentId, ACTIVE_MAINTENANCE_STATUSES);
            unserializedAvailable -= activeBulkMaintenance;
            if (qty > unserializedAvailable) {
                throw new BadRequestException(
                        "Maintenance units linked to active maintenance requests cannot be adjusted directly. "
                                + "Use maintenance endpoints to complete, retire, or cancel them."
                );
            }
        }
        if (qty > unserializedAvailable) {
            throw new BadRequestException(
                    "Insufficient unserialized " + from + " stock. Available for bulk adjustment: "
                            + Math.max(0, unserializedAvailable)
            );
        }
        if (from == InventoryStatus.AVAILABLE && to == InventoryStatus.RETIRED) {
            assertNoConfirmedBookingShortfall(
                    inv, (inv.getAvailableQuantity() - qty) + inv.getReservedQuantity() + inv.getIssuedQuantity());
        }

        applyBucketDelta(inv, from, -qty);
        applyBucketDelta(inv, to, qty);
        inv.getEquipment().syncAvailableStock(inv.getAvailableQuantity());
        EquipmentInventory saved = inventoryRepository.saveAndFlush(inv);

        recordMovement(
                inv.getEquipment(),
                null,
                movementTypeFor(from, to),
                from,
                to,
                qty,
                saved.getAvailableQuantity(),
                request.reason().strip(),
                owner
        );
        if (to == InventoryStatus.AVAILABLE) {
            eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(equipmentId));
        }

        return InventorySnapshot.from(saved);
    }

    @Transactional
    public InventorySnapshot updateThreshold(
            Long equipmentId,
            String ownerEmail,
            UpdateThresholdRequest request
    ) {
        User owner = requireCustodian(ownerEmail);
        EquipmentInventory inv = lockOwnedInventory(equipmentId, owner.getId());
        checkVersion(inv, request.version());

        inv.setLowStockThreshold(request.lowStockThreshold());
        return InventorySnapshot.from(inventoryRepository.saveAndFlush(inv));
    }

    @Transactional
    public AssetView registerAsset(Long equipmentId, String ownerEmail, RegisterAssetRequest request) {
        User owner = requireCustodian(ownerEmail);
        EquipmentInventory inv = lockOwnedInventory(equipmentId, owner.getId());

        InventoryStatus targetStatus = request.initialStatus() != null
                ? request.initialStatus()
                : InventoryStatus.AVAILABLE;

        if (targetStatus == InventoryStatus.RESERVED
                || targetStatus == InventoryStatus.ISSUED
                || targetStatus == InventoryStatus.RETIRED) {
            throw new BadRequestException("Assets can only be registered into AVAILABLE, DAMAGED, or MAINTENANCE.");
        }

        boolean fromExisting = request.allocateFromExistingStock() == null || request.allocateFromExistingStock();
        int quantityDelta;

        if (fromExisting) {
            long alreadyTracked = assetRepository.countByEquipmentIdAndStatus(equipmentId, targetStatus);
            int bucketCount = countInBucket(inv, targetStatus);
            if (bucketCount - alreadyTracked < 1) {
                throw new BadRequestException(
                        "All existing units in " + targetStatus
                                + " already have asset records. Add stock first or set allocateFromExistingStock=false."
                );
            }
            quantityDelta = 0;
        } else {
            if (targetStatus != InventoryStatus.AVAILABLE) {
                throw new BadRequestException("Newly added stock assets must start in AVAILABLE status.");
            }
            inv.setAvailableQuantity(Math.addExact(inv.getAvailableQuantity(), 1));
            inv.getEquipment().syncAvailableStock(inv.getAvailableQuantity());
            quantityDelta = 1;
        }

        if (inv.getTrackingMode() == TrackingMode.BULK) {
            inv.setTrackingMode(TrackingMode.HYBRID);
        }
        EquipmentInventory savedInv = inventoryRepository.saveAndFlush(inv);

        String assetCode = resolveUniqueAssetCode(equipmentId, request.assetCode());
        EquipmentAsset asset = new EquipmentAsset();
        asset.setEquipment(inv.getEquipment());
        asset.setAssetCode(assetCode);
        asset.setSerialNumber(trimToNull(request.serialNumber()));
        asset.setStatus(targetStatus);
        asset.setCondition(request.condition() != null ? request.condition() : inv.getEquipment().getCondition());
        asset.setNotes(trimToNull(request.notes()));
        EquipmentAsset savedAsset = assetRepository.saveAndFlush(asset);

        String defaultReason = fromExisting
                ? "Registered serialized asset for existing stock unit"
                : "Registered new serialized stock asset";
        recordMovement(
                inv.getEquipment(),
                savedAsset,
                MovementType.ASSET_REGISTER,
                fromExisting ? targetStatus : null,
                targetStatus,
                quantityDelta,
                savedInv.getAvailableQuantity(),
                trimToNull(request.reason()) != null ? request.reason().strip() : defaultReason,
                owner
        );
        if (quantityDelta > 0) {
            eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(equipmentId));
        }

        return AssetView.from(savedAsset);
    }

    public List<AssetView> listAssets(
            Long equipmentId,
            String ownerEmail,
            InventoryStatus status,
            String query
    ) {
        User owner = requireCustodian(ownerEmail);
        inventoryRepository.findByEquipmentIdAndEquipmentOwnerId(equipmentId, owner.getId())
                .orElseThrow(InventoryService::notFound);

        String pattern = query == null || query.isBlank() ? null : likePattern(query);
        return assetRepository.searchByEquipment(equipmentId, status, pattern)
                .stream()
                .map(AssetView::from)
                .toList();
    }

    public AssetView getAsset(Long equipmentId, Long assetId, String ownerEmail) {
        User owner = requireCustodian(ownerEmail);
        EquipmentAsset asset = assetRepository
                .findByIdAndEquipmentIdAndEquipmentOwnerId(assetId, equipmentId, owner.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Equipment asset not found."));
        return AssetView.from(asset);
    }

    @Transactional
    public AssetView updateAsset(
            Long equipmentId,
            Long assetId,
            String ownerEmail,
            UpdateAssetRequest request
    ) {
        User owner = requireCustodian(ownerEmail);
        // Canonical lock order: EquipmentListing -> EquipmentInventory -> EquipmentAsset
        lockOwnedListing(equipmentId, owner.getId(),
                () -> new ResourceNotFoundException("Equipment asset not found."));
        EquipmentAsset asset = assetRepository
                .findLockedByIdAndEquipmentIdAndOwnerId(assetId, equipmentId, owner.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Equipment asset not found."));

        if (asset.getVersion() != request.version()) {
            throw new DuplicateResourceException("Asset changed concurrently. Reload before saving.");
        }

        asset.setSerialNumber(trimToNull(request.serialNumber()));
        asset.setCondition(request.condition());
        asset.setNotes(trimToNull(request.notes()));
        return AssetView.from(assetRepository.saveAndFlush(asset));
    }

    public PagedResult<MovementView> getOwnerMovements(String ownerEmail, int page, int size) {
        User owner = requireCustodian(ownerEmail);
        validatePage(page, size);
        Page<InventoryMovement> result = movementRepository
                .findByEquipmentOwnerIdOrderByCreatedAtDescIdDesc(owner.getId(), PageRequest.of(page, size));
        return toPagedMovements(result);
    }

    public PagedResult<MovementView> getEquipmentMovements(
            Long equipmentId,
            String ownerEmail,
            int page,
            int size
    ) {
        User owner = requireCustodian(ownerEmail);
        validatePage(page, size);
        inventoryRepository.findByEquipmentIdAndEquipmentOwnerId(equipmentId, owner.getId())
                .orElseThrow(InventoryService::notFound);

        Page<InventoryMovement> result = movementRepository
                .findByEquipmentIdOrderByCreatedAtDescIdDesc(equipmentId, PageRequest.of(page, size));
        return toPagedMovements(result);
    }

    /**
     * Authoritative custodial verification shared by MaintenanceService.
     */
    public User requireVerifiedCustodian(String ownerEmail) {
        return requireCustodian(ownerEmail);
    }

    public void assertEquipmentOwned(Long equipmentId, Long ownerId) {
        inventoryRepository.findByEquipmentIdAndEquipmentOwnerId(equipmentId, ownerId)
                .orElseThrow(InventoryService::notFound);
    }

    public LockedMaintenanceContext lockAndMoveToMaintenance(
            Long equipmentId,
            User owner,
            InventoryStatus sourceStatus,
            Long assetId,
            int quantity,
            Condition condition,
            String reason
    ) {
        if (sourceStatus != InventoryStatus.AVAILABLE && sourceStatus != InventoryStatus.DAMAGED) {
            throw new BadRequestException("Maintenance can only originate from AVAILABLE or DAMAGED stock.");
        }

        // Canonical lock order: EquipmentListing -> EquipmentInventory -> EquipmentAsset
        EquipmentInventory inv = lockOwnedInventory(equipmentId, owner.getId());
        EquipmentAsset lockedAsset = null;

        if (assetId != null) {
            if (quantity != 1) {
                throw new BadRequestException("Serialized maintenance requests apply to exactly 1 asset unit.");
            }
            lockedAsset = assetRepository.findLockedByIdAndEquipmentIdAndOwnerId(assetId, equipmentId, owner.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Equipment asset not found."));
            if (maintenanceRecordRepository.existsByAssetIdAndStatusIn(assetId, ACTIVE_MAINTENANCE_STATUSES)) {
                throw new DuplicateResourceException(
                        "An active maintenance request already exists for asset " + lockedAsset.getAssetCode() + "."
                );
            }
            if (lockedAsset.getStatus() != sourceStatus) {
                throw new BadRequestException(
                        "Asset " + lockedAsset.getAssetCode() + " is currently "
                                + lockedAsset.getStatus() + ", not " + sourceStatus + "."
                );
            }
            if (countInBucket(inv, sourceStatus) < 1) {
                throw new BadRequestException("Insufficient " + sourceStatus + " stock count.");
            }
            if (condition != null) {
                lockedAsset.setCondition(condition);
            }
            lockedAsset.setStatus(InventoryStatus.MAINTENANCE);
            lockedAsset = assetRepository.saveAndFlush(lockedAsset);
        } else {
            if (inv.getTrackingMode() == TrackingMode.SERIALIZED) {
                throw new BadRequestException("Listing uses SERIALIZED mode; select an assetId for maintenance.");
            }
            if (quantity < 1) {
                throw new BadRequestException("Maintenance quantity must be at least 1.");
            }
            long serializedInSource = assetRepository.countByEquipmentIdAndStatus(equipmentId, sourceStatus);
            long eligibleBulk = (long) countInBucket(inv, sourceStatus) - serializedInSource;
            if (quantity > eligibleBulk) {
                throw new BadRequestException(
                        "Insufficient unserialized " + sourceStatus + " stock available for maintenance ("
                                + Math.max(0, eligibleBulk) + " eligible)."
                );
            }
        }

        applyBucketDelta(inv, sourceStatus, -quantity);
        applyBucketDelta(inv, InventoryStatus.MAINTENANCE, quantity);
        inv.getEquipment().syncAvailableStock(inv.getAvailableQuantity());
        EquipmentInventory savedInv = inventoryRepository.saveAndFlush(inv);

        recordMovement(
                savedInv.getEquipment(),
                lockedAsset,
                MovementType.MAINTENANCE_START,
                sourceStatus,
                InventoryStatus.MAINTENANCE,
                quantity,
                savedInv.getAvailableQuantity(),
                reason,
                owner
        );
        return new LockedMaintenanceContext(savedInv, lockedAsset);
    }

    /**
     * Returns AVAILABLE serialized assets belonging to equipmentId that are not currently assigned to an open rental.
     */
    @Transactional(readOnly = true)
    public List<AssetView> getEligibleAvailableAssets(Long equipmentId, Long ownerId) {
        inventoryRepository.findByEquipmentIdAndEquipmentOwnerId(equipmentId, ownerId)
                .orElseThrow(InventoryService::notFound);
        return assetRepository.searchByEquipment(equipmentId, InventoryStatus.AVAILABLE, null).stream()
                .filter(asset -> !assignmentRepository.existsActiveAssignmentForAsset(asset.getId()))
                .map(AssetView::from)
                .toList();
    }

    /**
     * Atomically transitions physical inventory and optional serialized assets from AVAILABLE -> ISSUED
     * under an active EquipmentListing PESSIMISTIC_WRITE lock held by the caller.
     */
    public List<EquipmentAsset> issueStockUnderLock(
            EquipmentListing listing,
            int quantity,
            List<Long> requestedAssetIds,
            User actor,
            String bookingReference
    ) {
        if (quantity < 1) {
            throw new BadRequestException("Issued quantity must be at least 1.");
        }
        EquipmentInventory inv = inventoryRepository.findLockedForOwner(listing.getId(), listing.getOwner().getId())
                .orElseThrow(InventoryService::notFound);

        List<Long> distinctIds = requestedAssetIds == null
                ? List.of()
                : requestedAssetIds.stream().filter(id -> id != null).distinct().sorted().toList();
        if (requestedAssetIds != null && distinctIds.size() != requestedAssetIds.size()) {
            throw new BadRequestException("Duplicate asset IDs are not permitted in a handover.");
        }

        if (inv.getTrackingMode() == TrackingMode.SERIALIZED && distinctIds.size() != quantity) {
            throw new BadRequestException(
                    "Serialized equipment requires selecting exactly " + quantity + " physical asset(s)."
            );
        }
        if (inv.getTrackingMode() == TrackingMode.BULK && !distinctIds.isEmpty()) {
            throw new BadRequestException("Bulk-tracked equipment does not use serialized asset assignments.");
        }
        if (distinctIds.size() > quantity) {
            throw new BadRequestException("Cannot assign more serialized assets than requested quantity (" + quantity + ").");
        }
        if (inv.getAvailableQuantity() < quantity) {
            throw new DuplicateResourceException(
                    "Insufficient physical AVAILABLE inventory to issue " + quantity
                            + " unit(s) (available: " + inv.getAvailableQuantity() + ")."
            );
        }

        int unserializedNeeded = quantity - distinctIds.size();
        if (unserializedNeeded > 0) {
            long trackedAvailable = assetRepository.countByEquipmentIdAndStatus(
                    listing.getId(), InventoryStatus.AVAILABLE);
            long eligibleUnserialized = (long) inv.getAvailableQuantity() - trackedAvailable;
            if (unserializedNeeded > eligibleUnserialized) {
                throw new BadRequestException(
                        "Only " + Math.max(0L, eligibleUnserialized)
                                + " unserialized unit(s) available; select serialized asset code(s) for remaining unit(s)."
                );
            }
        }

        List<EquipmentAsset> lockedAssets = new ArrayList<>();
        for (Long assetId : distinctIds) {
            EquipmentAsset asset = assetRepository
                    .findLockedByIdAndEquipmentIdAndOwnerId(assetId, listing.getId(), listing.getOwner().getId())
                    .orElseThrow(() -> new BadRequestException("Asset ID " + assetId + " does not belong to this equipment."));
            if (asset.getStatus() != InventoryStatus.AVAILABLE) {
                throw new DuplicateResourceException(
                        "Asset " + asset.getAssetCode() + " is currently " + asset.getStatus() + " and cannot be issued."
                );
            }
            if (assignmentRepository.existsActiveAssignmentForAsset(asset.getId())) {
                throw new DuplicateResourceException(
                        "Asset " + asset.getAssetCode() + " is already assigned to an active rental."
                );
            }
            if (maintenanceRecordRepository.existsByAssetIdAndStatusIn(asset.getId(), ACTIVE_MAINTENANCE_STATUSES)) {
                throw new DuplicateResourceException(
                        "Asset " + asset.getAssetCode() + " has an active maintenance ticket."
                );
            }
            asset.setStatus(InventoryStatus.ISSUED);
            lockedAssets.add(assetRepository.saveAndFlush(asset));
        }

        applyBucketDelta(inv, InventoryStatus.AVAILABLE, -quantity);
        applyBucketDelta(inv, InventoryStatus.ISSUED, quantity);
        int workingAfterIssue = inv.getAvailableQuantity() + inv.getReservedQuantity() + inv.getIssuedQuantity();
        listing.syncCustodyStock(inv.getAvailableQuantity(), workingAfterIssue);
        EquipmentInventory savedInv = inventoryRepository.saveAndFlush(inv);

        if (!lockedAssets.isEmpty()) {
            for (EquipmentAsset asset : lockedAssets) {
                recordMovement(
                        listing,
                        asset,
                        MovementType.ISSUE,
                        InventoryStatus.AVAILABLE,
                        InventoryStatus.ISSUED,
                        1,
                        savedInv.getAvailableQuantity(),
                        "Rental handover issued (" + bookingReference + ")",
                        actor
                );
            }
        }
        if (unserializedNeeded > 0) {
            recordMovement(
                    listing,
                    null,
                    MovementType.ISSUE,
                    InventoryStatus.AVAILABLE,
                    InventoryStatus.ISSUED,
                    unserializedNeeded,
                    savedInv.getAvailableQuantity(),
                    "Rental handover issued (" + bookingReference + ")",
                    actor
            );
        }
        return lockedAssets;
    }

    /**
     * Atomically restores returned physical stock from ISSUED -> AVAILABLE / DAMAGED / MAINTENANCE
     * under parent EquipmentListing lock.
     */
    public List<EquipmentAsset> returnStockUnderLock(
            EquipmentListing listing,
            List<Long> assignedAssetIds,
            int totalQty,
            int goodQty,
            int faultQty,
            InventoryStatus faultTargetStatus,
            Set<Long> faultAssetIds,
            Map<Long, Condition> updatedAssetConditions,
            User actor,
            String bookingReference,
            String reasonSummary
    ) {
        if (goodQty < 0 || faultQty < 0 || goodQty + faultQty != totalQty) {
            throw new BadRequestException("Good and damaged quantities must sum to issued quantity (" + totalQty + ").");
        }
        if (faultQty > 0 && faultTargetStatus != InventoryStatus.DAMAGED && faultTargetStatus != InventoryStatus.MAINTENANCE) {
            throw new BadRequestException("Damaged units must target DAMAGED or MAINTENANCE status.");
        }

        EquipmentInventory inv = inventoryRepository.findLockedForOwner(listing.getId(), listing.getOwner().getId())
                .orElseThrow(InventoryService::notFound);
        if (inv.getIssuedQuantity() < totalQty) {
            throw new BadRequestException(
                    "Insufficient ISSUED stock balance (" + inv.getIssuedQuantity() + ") to return " + totalQty + " unit(s)."
            );
        }

        List<EquipmentAsset> faultAssets = new ArrayList<>();
        List<Long> sortedAssetIds = assignedAssetIds == null
                ? List.of()
                : assignedAssetIds.stream().distinct().sorted().toList();

        int assignedFaultCount = 0;
        int assignedGoodCount = 0;

        for (Long assetId : sortedAssetIds) {
            EquipmentAsset asset = assetRepository
                    .findLockedByIdAndEquipmentIdAndOwnerId(assetId, listing.getId(), listing.getOwner().getId())
                    .orElseThrow(() -> new BadRequestException("Assigned asset " + assetId + " not found."));
            if (asset.getStatus() != InventoryStatus.ISSUED) {
                throw new DuplicateResourceException("Asset " + asset.getAssetCode() + " is not currently ISSUED.");
            }
            boolean isFault = faultAssetIds.contains(assetId);
            if (!isFault && faultAssetIds.isEmpty() && assignedFaultCount < faultQty && assignedAssetIds.size() == faultQty) {
                isFault = true;
            }
            if (isFault) {
                assignedFaultCount++;
                asset.setStatus(faultTargetStatus);
                faultAssets.add(asset);
            } else {
                assignedGoodCount++;
                asset.setStatus(InventoryStatus.AVAILABLE);
            }
            Condition nextCond = updatedAssetConditions.get(assetId);
            if (nextCond != null) {
                asset.setCondition(nextCond);
            }
            assetRepository.saveAndFlush(asset);
        }

        if (!sortedAssetIds.isEmpty()) {
            if (assignedFaultCount > faultQty) {
                throw new BadRequestException("Damaged serialized assets (" + assignedFaultCount + ") exceed damaged quantity (" + faultQty + ").");
            }
            if (sortedAssetIds.size() == totalQty && (assignedFaultCount != faultQty || assignedGoodCount != goodQty)) {
                throw new BadRequestException("Per-asset inspection counts must match good (" + goodQty + ") and damaged (" + faultQty + ") totals.");
            }
        }

        applyBucketDelta(inv, InventoryStatus.ISSUED, -totalQty);
        if (goodQty > 0) {
            applyBucketDelta(inv, InventoryStatus.AVAILABLE, goodQty);
        }
        if (faultQty > 0) {
            applyBucketDelta(inv, faultTargetStatus, faultQty);
        }
        int workingAfterReturn = inv.getAvailableQuantity() + inv.getReservedQuantity() + inv.getIssuedQuantity();
        listing.syncCustodyStock(inv.getAvailableQuantity(), workingAfterReturn);
        EquipmentInventory savedInv = inventoryRepository.saveAndFlush(inv);

        if (goodQty > 0) {
            recordMovement(
                    listing,
                    null,
                    MovementType.RETURN,
                    InventoryStatus.ISSUED,
                    InventoryStatus.AVAILABLE,
                    goodQty,
                    savedInv.getAvailableQuantity(),
                    "Return inspection passed (" + bookingReference + "): " + reasonSummary,
                    actor
            );
        }
        if (faultQty > 0) {
            recordMovement(
                    listing,
                    faultAssets.size() == 1 ? faultAssets.get(0) : null,
                    MovementType.RETURN,
                    InventoryStatus.ISSUED,
                    faultTargetStatus,
                    faultQty,
                    savedInv.getAvailableQuantity(),
                    "Return inspection damage (" + bookingReference + "): " + reasonSummary,
                    actor
            );
        }
        return faultAssets;
    }

    /**
     * Acquires EquipmentListing -> EquipmentInventory -> EquipmentAsset locks prior to MaintenanceRecord lock.
     */
    public LockedMaintenanceContext lockForMaintenanceResolution(Long equipmentId, Long assetId, Long ownerId) {
        EquipmentInventory inv = lockOwnedInventory(equipmentId, ownerId);
        EquipmentAsset asset = null;
        if (assetId != null) {
            asset = assetRepository.findLockedByIdAndEquipmentIdAndOwnerId(assetId, equipmentId, ownerId)
                    .orElseThrow(() -> new ResourceNotFoundException("Equipment asset not found."));
        }
        return new LockedMaintenanceContext(inv, asset);
    }

    public void finalizeMaintenanceMove(
            LockedMaintenanceContext lockCtx,
            int quantity,
            InventoryStatus targetStatus,
            Condition repairedCondition,
            MovementType movementType,
            User actor,
            String reason
    ) {
        EquipmentInventory inv = lockCtx.inventory();
        EquipmentAsset asset = lockCtx.asset();

        if (asset != null) {
            if (quantity != 1) {
                throw new BadRequestException("Serialized maintenance resolution applies to 1 unit.");
            }
            if (asset.getStatus() != InventoryStatus.MAINTENANCE) {
                throw new BadRequestException("Asset " + asset.getAssetCode() + " is no longer in MAINTENANCE.");
            }
            asset.setStatus(targetStatus);
            if (repairedCondition != null && targetStatus != InventoryStatus.RETIRED) {
                asset.setCondition(repairedCondition);
            }
            assetRepository.saveAndFlush(asset);
        }

        applyBucketDelta(inv, InventoryStatus.MAINTENANCE, -quantity);
        applyBucketDelta(inv, targetStatus, quantity);
        inv.getEquipment().syncAvailableStock(inv.getAvailableQuantity());
        EquipmentInventory savedInv = inventoryRepository.saveAndFlush(inv);

        recordMovement(
                savedInv.getEquipment(),
                asset,
                movementType,
                InventoryStatus.MAINTENANCE,
                targetStatus,
                quantity,
                savedInv.getAvailableQuantity(),
                reason,
                actor
        );
        if (targetStatus == InventoryStatus.AVAILABLE) {
            eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(savedInv.getEquipmentId()));
        }
    }

    public record LockedMaintenanceContext(EquipmentInventory inventory, EquipmentAsset asset) {
    }

    private InventorySnapshot adjustSingleSerializedAsset(
            EquipmentInventory inv,
            Long assetId,
            User owner,
            InventoryStatus from,
            InventoryStatus to,
            String reason
    ) {
        EquipmentAsset asset = assetRepository
                .findLockedByIdAndEquipmentIdAndOwnerId(assetId, inv.getEquipmentId(), owner.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Equipment asset not found."));

        if (from == InventoryStatus.MAINTENANCE
                && maintenanceRecordRepository.existsByAssetIdAndStatusIn(assetId, ACTIVE_MAINTENANCE_STATUSES)) {
            throw new BadRequestException(
                    "Asset " + asset.getAssetCode() + " has an active maintenance request. "
                            + "Use maintenance endpoints to complete, retire, or cancel it."
            );
        }

        if (asset.getStatus() != from) {
            throw new BadRequestException(
                    "Asset " + asset.getAssetCode() + " is currently " + asset.getStatus() + ", not " + from + "."
            );
        }
        if (countInBucket(inv, from) < 1) {
            throw new BadRequestException("Insufficient " + from + " stock count to transition asset.");
        }
        if (from == InventoryStatus.AVAILABLE && to == InventoryStatus.RETIRED) {
            assertNoConfirmedBookingShortfall(
                    inv, (inv.getAvailableQuantity() - 1) + inv.getReservedQuantity() + inv.getIssuedQuantity());
        }

        applyBucketDelta(inv, from, -1);
        applyBucketDelta(inv, to, 1);
        asset.setStatus(to);
        inv.getEquipment().syncAvailableStock(inv.getAvailableQuantity());

        assetRepository.saveAndFlush(asset);
        EquipmentInventory saved = inventoryRepository.saveAndFlush(inv);

        recordMovement(
                inv.getEquipment(),
                asset,
                movementTypeFor(from, to),
                from,
                to,
                1,
                saved.getAvailableQuantity(),
                reason,
                owner
        );
        if (to == InventoryStatus.AVAILABLE) {
            eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(inv.getEquipmentId()));
        }

        return InventorySnapshot.from(saved);
    }

    private void validateTransition(InventoryStatus from, InventoryStatus to) {
        if (from == InventoryStatus.RESERVED || from == InventoryStatus.ISSUED
                || to == InventoryStatus.RESERVED || to == InventoryStatus.ISSUED) {
            throw new BadRequestException("RESERVED and ISSUED states are reserved for the future booking system.");
        }
        if (from == to) {
            throw new BadRequestException("Source and target status must differ.");
        }
        Set<InventoryStatus> allowed = ALLOWED_TRANSITIONS.get(from);
        if (allowed == null || !allowed.contains(to)) {
            throw new BadRequestException("Invalid inventory transition from " + from + " to " + to + ".");
        }
    }

    private MovementType movementTypeFor(InventoryStatus from, InventoryStatus to) {
        if (to == InventoryStatus.DAMAGED) {
            return MovementType.MARK_DAMAGED;
        }
        if (to == InventoryStatus.MAINTENANCE) {
            return MovementType.MAINTENANCE_START;
        }
        if (from == InventoryStatus.MAINTENANCE && to == InventoryStatus.AVAILABLE) {
            return MovementType.MAINTENANCE_COMPLETE;
        }
        if (to == InventoryStatus.RETIRED) {
            return MovementType.RETIRE;
        }
        return MovementType.STOCK_ADJUST;
    }

    private int countInBucket(EquipmentInventory inv, InventoryStatus status) {
        return switch (status) {
            case AVAILABLE -> inv.getAvailableQuantity();
            case RESERVED -> inv.getReservedQuantity();
            case ISSUED -> inv.getIssuedQuantity();
            case DAMAGED -> inv.getDamagedQuantity();
            case MAINTENANCE -> inv.getMaintenanceQuantity();
            case RETIRED -> inv.getRetiredQuantity();
        };
    }

    private void applyBucketDelta(EquipmentInventory inv, InventoryStatus status, int delta) {
        int next = countInBucket(inv, status) + delta;
        if (next < 0) {
            throw new BadRequestException("Operation would result in negative " + status + " inventory.");
        }
        switch (status) {
            case AVAILABLE -> inv.setAvailableQuantity(next);
            case RESERVED -> inv.setReservedQuantity(next);
            case ISSUED -> inv.setIssuedQuantity(next);
            case DAMAGED -> inv.setDamagedQuantity(next);
            case MAINTENANCE -> inv.setMaintenanceQuantity(next);
            case RETIRED -> inv.setRetiredQuantity(next);
        }
    }

    private void recordMovement(
            EquipmentListing equipment,
            EquipmentAsset asset,
            MovementType type,
            InventoryStatus previousStatus,
            InventoryStatus newStatus,
            int quantityDelta,
            int availableAfter,
            String reason,
            User actor
    ) {
        InventoryMovement movement = new InventoryMovement();
        movement.setEquipment(equipment);
        movement.setAsset(asset);
        movement.setMovementType(type);
        movement.setPreviousStatus(previousStatus);
        movement.setNewStatus(newStatus);
        movement.setQuantityDelta(quantityDelta);
        movement.setAvailableAfter(availableAfter);
        movement.setReason(reason);
        movement.setPerformedBy(actor);
        movementRepository.save(movement);
    }

    private String resolveUniqueAssetCode(Long equipmentId, String requestedCode) {
        String normalized = trimToNull(requestedCode);
        if (normalized != null) {
            String upper = normalized.toUpperCase(Locale.ROOT);
            if (assetRepository.existsByAssetCodeIgnoreCase(upper)) {
                throw new DuplicateResourceException("Asset code '" + upper + "' already exists.");
            }
            return upper;
        }

        for (int attempt = 0; attempt < 16; attempt++) {
            String candidate = "PP-" + equipmentId + "-" + randomCodeToken(6);
            if (!assetRepository.existsByAssetCodeIgnoreCase(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Unable to generate a unique asset code");
    }

    private String randomCodeToken(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        }
        return sb.toString();
    }

    private EquipmentInventory lockOwnedInventory(Long equipmentId, Long ownerId) {
        // Canonical lock order prevents AB-BA deadlocks with EquipmentService.edit():
        // EquipmentListing (parent) -> EquipmentInventory -> EquipmentAsset
        lockOwnedListing(equipmentId, ownerId, InventoryService::notFound);
        return inventoryRepository.findLockedForOwner(equipmentId, ownerId)
                .orElseThrow(InventoryService::notFound);
    }

    private EquipmentListing lockOwnedListing(
            Long equipmentId,
            Long ownerId,
            Supplier<ResourceNotFoundException> notFoundSupplier
    ) {
        List<EquipmentListing> matches = entityManager.createQuery(
                        "SELECT e FROM EquipmentListing e WHERE e.id = :equipmentId AND e.owner.id = :ownerId",
                        EquipmentListing.class
                )
                .setParameter("equipmentId", equipmentId)
                .setParameter("ownerId", ownerId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
        if (matches.isEmpty()) {
            throw notFoundSupplier.get();
        }
        return matches.get(0);
    }

    private void checkVersion(EquipmentInventory inv, Long expectedVersion) {
        if (expectedVersion != null && inv.getVersion() != expectedVersion) {
            throw new DuplicateResourceException("Inventory changed concurrently. Reload before saving.");
        }
    }

    private void assertNoConfirmedBookingShortfall(EquipmentInventory inv, int resultingWorkingCapacity) {
        LocalDate today = LocalDate.now(bookingClock);
        List<Booking> commitments = bookingRepository.findRelevantCapacityBookings(
                inv.getEquipmentId(),
                List.of(BookingStatus.CONFIRMED, BookingStatus.ISSUED),
                today,
                today.plusYears(2),
                today
        );
        if (commitments.isEmpty()) {
            return;
        }
        LocalDate horizonEnd = commitments.stream()
                .map(Booking::getEndDate)
                .max(LocalDate::compareTo)
                .orElse(today.plusDays(1));
        if (!horizonEnd.isAfter(today)) {
            horizonEnd = today.plusDays(1);
        }
        List<IntervalDemand> demands = commitments.stream()
                .map(b -> new IntervalDemand(b.getStartDate(), b.getEndDate(), b.getRequestedQuantity(), b.getStatus()))
                .toList();
        int peakCommitted = AvailabilityCalculator.computePeakDemand(demands, today, horizonEnd, today).peakConcurrent();
        if (peakCommitted > resultingWorkingCapacity) {
            String refs = commitments.stream()
                    .limit(3)
                    .map(Booking::getBookingReference)
                    .collect(Collectors.joining(", "));
            throw new DuplicateResourceException(
                    "Cannot reduce or retire healthy stock below peak confirmed booking demand (peak committed: "
                            + peakCommitted + ", remaining capacity: " + resultingWorkingCapacity
                            + ", active bookings: " + refs + "). Cancel or resolve affected bookings first."
            );
        }
    }

    private User requireCustodian(String email) {
        User user = userService.requirePrivilegedVerifiedUser(email);
        if (!user.requiresAdminVerification()) {
            throw new ForbiddenOperationException("An approved owner or club account is required.");
        }
        return user;
    }

    private boolean matchesEquipmentFilter(EquipmentInventory inv, String filter) {
        EquipmentListing eq = inv.getEquipment();
        return eq.getName().toLowerCase(Locale.ROOT).contains(filter)
                || eq.getCategory().getName().toLowerCase(Locale.ROOT).contains(filter)
                || eq.getLocation().toLowerCase(Locale.ROOT).contains(filter);
    }

    private void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new BadRequestException("Invalid page or size parameter (size must be 1-100).");
        }
    }

    private PagedResult<MovementView> toPagedMovements(Page<InventoryMovement> page) {
        List<MovementView> items = page.getContent().stream().map(MovementView::from).toList();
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

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Equipment inventory not found.");
    }
}
