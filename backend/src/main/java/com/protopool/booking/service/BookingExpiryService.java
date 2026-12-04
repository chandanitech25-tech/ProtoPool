package com.protopool.booking.service;

import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingLifecycle;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.repository.BookingRepository;
import com.protopool.equipment.EquipmentListing;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Concurrency-safe and restart-resilient expiration processor for PENDING bookings.
 * Acquires canonical EquipmentListing -> Booking pessimistic locks per candidate row inside
 * isolated REQUIRES_NEW / READ_COMMITTED transactions so concurrent owner approvals or
 * parallel scheduler instances cannot create conflicting states.
 */
@Service
public class BookingExpiryService {

    private static final Logger log = LoggerFactory.getLogger(BookingExpiryService.class);
    private static final int BATCH_SIZE = 100;

    private final BookingRepository bookingRepository;
    private final EntityManager entityManager;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final Duration pendingExpiryDuration;
    private final TransactionTemplate requiresNewTx;

    @Autowired
    public BookingExpiryService(
            BookingRepository bookingRepository,
            EntityManager entityManager,
            ApplicationEventPublisher eventPublisher,
            PlatformTransactionManager transactionManager,
            Clock clock,
            @Value("${protopool.booking.pending-expiry-hours:48}") long pendingExpiryHours
    ) {
        if (pendingExpiryHours < 1) {
            throw new IllegalArgumentException("protopool.booking.pending-expiry-hours must be >= 1");
        }
        this.bookingRepository = bookingRepository;
        this.entityManager = entityManager;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.pendingExpiryDuration = Duration.ofHours(pendingExpiryHours);
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNewTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public int expireDuePendingBookings() {
        return expireDuePendingBookingsAt(clock.instant());
    }

    public int expireDuePendingBookingsAt(Instant asOf) {
        Instant fallbackCutoff = asOf.minus(pendingExpiryDuration);
        int totalExpired = 0;

        while (true) {
            List<Long> candidateIds = bookingRepository.findDuePendingBookingIds(
                    asOf, fallbackCutoff, PageRequest.of(0, BATCH_SIZE));
            if (candidateIds.isEmpty()) {
                break;
            }
            int expiredInBatch = 0;
            for (Long bookingId : candidateIds) {
                if (expireSingleBooking(bookingId, asOf)) {
                    expiredInBatch++;
                    totalExpired++;
                }
            }
            if (expiredInBatch == 0 || candidateIds.size() < BATCH_SIZE) {
                break;
            }
        }
        return totalExpired;
    }

    public boolean expireSingleBooking(Long bookingId, Instant asOf) {
        Boolean result = requiresNewTx.execute(status -> {
            Long equipmentId = bookingRepository.findEquipmentIdById(bookingId).orElse(null);
            if (equipmentId == null) {
                return false;
            }

            // Canonical lock order: EquipmentListing -> Booking
            List<EquipmentListing> lockedListings = entityManager.createQuery(
                            "SELECT e FROM EquipmentListing e WHERE e.id = :equipmentId",
                            EquipmentListing.class
                    )
                    .setParameter("equipmentId", equipmentId)
                    .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                    .getResultList();
            if (lockedListings.isEmpty()) {
                return false;
            }

            Booking booking = bookingRepository.findLockedById(bookingId).orElse(null);
            if (booking == null || booking.getStatus() != BookingStatus.PENDING) {
                return false;
            }
            if (!isPendingExpired(booking, asOf)) {
                return false;
            }
            if (!BookingLifecycle.isTransitionAllowed(booking.getStatus(), BookingStatus.EXPIRED)) {
                return false;
            }

            booking.setStatus(BookingStatus.EXPIRED);
            if (booking.getExpiresAt() == null) {
                booking.setExpiresAt(asOf);
            }
            booking.setCancellationReason("Expired automatically after pending approval window elapsed.");
            bookingRepository.saveAndFlush(booking);
            eventPublisher.publishEvent(new EquipmentAvailabilityChangedEvent(equipmentId));

            log.info("BOOKING_AUDIT action=EXPIRE bookingId={} ref={} equipmentId={} expiredAt={}",
                    booking.getId(), booking.getBookingReference(), equipmentId, asOf);
            return true;
        });
        return Boolean.TRUE.equals(result);
    }

    private boolean isPendingExpired(Booking booking, Instant now) {
        if (booking.getExpiresAt() != null) {
            return !booking.getExpiresAt().isAfter(now);
        }
        return !booking.getRequestedAt().plus(pendingExpiryDuration).isAfter(now);
    }
}
