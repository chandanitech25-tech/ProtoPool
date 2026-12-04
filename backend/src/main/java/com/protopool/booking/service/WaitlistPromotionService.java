package com.protopool.booking.service;

import com.protopool.booking.dto.BookingDtos.AvailabilityResponse;
import com.protopool.booking.dto.WaitlistDtos.WaitlistReconcileResponse;
import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistLifecycle;
import com.protopool.booking.model.WaitlistStatus;
import com.protopool.booking.repository.WaitlistQueueRepository;
import com.protopool.equipment.EquipmentListing;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Concurrency-safe FIFO waitlist evaluator and expiration reconciliation engine.
 * Listens AFTER_COMMIT to availability-increasing domain events and also sweeps overdue
 * waitlist notifications deterministically using REQUIRES_NEW / READ_COMMITTED transactions
 * under canonical EquipmentListing -> EquipmentInventory -> WaitlistEntry locks.
 */
@Service
public class WaitlistPromotionService {

    private static final Logger log = LoggerFactory.getLogger(WaitlistPromotionService.class);
    private static final int BATCH_SIZE = 100;

    private final WaitlistQueueRepository waitlistRepository;
    private final EquipmentInventoryRepository inventoryRepository;
    private final BookingAvailabilityService availabilityService;
    private final EntityManager entityManager;
    private final Clock clock;
    private final ZoneId businessZone;
    private final Duration notificationExpiryDuration;
    private final TransactionTemplate requiresNewTx;

    @Autowired
    public WaitlistPromotionService(
            WaitlistQueueRepository waitlistRepository,
            EquipmentInventoryRepository inventoryRepository,
            BookingAvailabilityService availabilityService,
            EntityManager entityManager,
            PlatformTransactionManager transactionManager,
            Clock clock,
            @Value("${protopool.booking.timezone:Asia/Kolkata}") String timezoneId,
            @Value("${protopool.waitlist.notification-expiry-hours:12}") long notificationExpiryHours
    ) {
        if (notificationExpiryHours < 1) {
            throw new IllegalArgumentException("protopool.waitlist.notification-expiry-hours must be >= 1");
        }
        this.waitlistRepository = waitlistRepository;
        this.inventoryRepository = inventoryRepository;
        this.availabilityService = availabilityService;
        this.entityManager = entityManager;
        this.clock = clock;
        this.businessZone = ZoneId.of(timezoneId);
        this.notificationExpiryDuration = Duration.ofHours(notificationExpiryHours);
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNewTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onEquipmentAvailabilityChanged(EquipmentAvailabilityChangedEvent event) {
        if (event == null || event.equipmentId() == null) {
            return;
        }
        try {
            evaluateEquipmentQueueAt(event.equipmentId(), clock.instant());
        } catch (RuntimeException ex) {
            log.warn("Post-commit waitlist evaluation skipped for equipmentId={}; scheduled reconciliation will recover: {}",
                    event.equipmentId(), ex.getMessage());
        }
    }

    public WaitlistReconcileResponse evaluateEquipmentQueue(Long equipmentId) {
        return evaluateEquipmentQueueAt(equipmentId, clock.instant());
    }

    public WaitlistReconcileResponse evaluateEquipmentQueueAt(Long equipmentId, Instant asOf) {
        WaitlistReconcileResponse result = requiresNewTx.execute(txStatus -> {
            List<EquipmentListing> lockedListings = entityManager.createQuery(
                            "SELECT e FROM EquipmentListing e WHERE e.id = :equipmentId",
                            EquipmentListing.class
                    )
                    .setParameter("equipmentId", equipmentId)
                    .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                    .getResultList();
            if (lockedListings.isEmpty()) {
                return new WaitlistReconcileResponse(0, 0);
            }
            EquipmentListing listing = lockedListings.get(0);
            inventoryRepository.findLockedForOwner(equipmentId, listing.getOwner().getId());

            LocalDate today = LocalDate.ofInstant(asOf, businessZone);
            int expired = expireOverdueEntriesUnderLock(equipmentId, asOf, today);

            if (listing.getStatus() != EquipmentListing.Status.ACTIVE
                    || !listing.getOwner().requiresAdminVerification()
                    || !listing.getOwner().isPrivilegedAccessUnlocked()) {
                return new WaitlistReconcileResponse(expired, 0);
            }

            // At most one open active notification per equipment listing while response window stays open
            if (waitlistRepository.existsOpenNotificationForEquipment(equipmentId, asOf)) {
                return new WaitlistReconcileResponse(expired, 0);
            }

            List<Long> firstWaitingIds = waitlistRepository.findFirstWaitingIdsByEquipmentId(
                    equipmentId, PageRequest.of(0, 1));
            if (firstWaitingIds.isEmpty()) {
                return new WaitlistReconcileResponse(expired, 0);
            }

            WaitlistEntry head = waitlistRepository.findLockedById(firstWaitingIds.get(0)).orElse(null);
            if (head == null || head.getStatus() != WaitlistStatus.WAITING) {
                return new WaitlistReconcileResponse(expired, 0);
            }
            if (head.getStartDate().isBefore(today)) {
                transitionToExpired(head);
                return new WaitlistReconcileResponse(expired + 1, 0);
            }

            AvailabilityResponse availability = availabilityService.computeAvailability(
                    listing,
                    head.getStartDate(),
                    head.getEndDate(),
                    head.getRequestedQuantity(),
                    today
            );
            // Strict FIFO (head-of-line blocking): if head cannot be fulfilled, do not skip to later entries
            if (!availability.fulfillable()) {
                return new WaitlistReconcileResponse(expired, 0);
            }

            if (!WaitlistLifecycle.isTransitionAllowed(head.getStatus(), WaitlistStatus.NOTIFIED)) {
                return new WaitlistReconcileResponse(expired, 0);
            }
            head.setStatus(WaitlistStatus.NOTIFIED);
            head.setNotifiedAt(asOf);
            head.setExpiresAt(asOf.plus(notificationExpiryDuration));
            waitlistRepository.saveAndFlush(head);

            log.info("WAITLIST_AUDIT action=NOTIFY waitlistId={} equipmentId={} studentId={} expiresAt={}",
                    head.getId(), equipmentId, head.getStudent().getId(), head.getExpiresAt());
            return new WaitlistReconcileResponse(expired, 1);
        });
        return result != null ? result : new WaitlistReconcileResponse(0, 0);
    }

    public WaitlistReconcileResponse reconcileAndExpireAll() {
        return reconcileAndExpireAllAt(clock.instant());
    }

    public WaitlistReconcileResponse reconcileAndExpireAllAt(Instant asOf) {
        LocalDate today = LocalDate.ofInstant(asOf, businessZone);
        Set<Long> equipmentIds = new LinkedHashSet<>();
        equipmentIds.addAll(waitlistRepository.findEquipmentIdsWithDueWaitlistExpiries(
                asOf, today, PageRequest.of(0, BATCH_SIZE)));
        equipmentIds.addAll(waitlistRepository.findEquipmentIdsWithWaitingEntries(
                today, PageRequest.of(0, BATCH_SIZE)));

        int totalExpired = 0;
        int totalNotified = 0;
        for (Long equipmentId : equipmentIds) {
            WaitlistReconcileResponse step = evaluateEquipmentQueueAt(equipmentId, asOf);
            totalExpired += step.expiredCount();
            totalNotified += step.notifiedCount();
        }
        return new WaitlistReconcileResponse(totalExpired, totalNotified);
    }

    private int expireOverdueEntriesUnderLock(Long equipmentId, Instant now, LocalDate today) {
        List<WaitlistEntry> due = waitlistRepository.findExpiredCandidatesForEquipment(equipmentId, now, today);
        int expiredCount = 0;
        for (WaitlistEntry candidate : due) {
            WaitlistEntry locked = waitlistRepository.findLockedById(candidate.getId()).orElse(null);
            if (locked == null || !WaitlistLifecycle.isTransitionAllowed(locked.getStatus(), WaitlistStatus.EXPIRED)) {
                continue;
            }
            boolean stillDue = locked.getStartDate().isBefore(today)
                    || (locked.getStatus() == WaitlistStatus.NOTIFIED
                    && locked.getExpiresAt() != null
                    && !locked.getExpiresAt().isAfter(now));
            if (stillDue) {
                transitionToExpired(locked);
                expiredCount++;
            }
        }
        return expiredCount;
    }

    private void transitionToExpired(WaitlistEntry entry) {
        WaitlistStatus prev = entry.getStatus();
        entry.setStatus(WaitlistStatus.EXPIRED);
        waitlistRepository.saveAndFlush(entry);
        log.info("WAITLIST_AUDIT action=EXPIRE waitlistId={} previousStatus={} equipmentId={} studentId={}",
                entry.getId(), prev, entry.getEquipment().getId(), entry.getStudent().getId());
    }
}
