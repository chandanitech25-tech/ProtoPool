package com.protopool.booking.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled job sweeping overdue PENDING booking requests across restarts and instances safely.
 */
@Component
@ConditionalOnProperty(
        value = "protopool.booking.expiry-scheduler-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class BookingExpiryScheduler {

    private static final Logger log = LoggerFactory.getLogger(BookingExpiryScheduler.class);

    private final BookingExpiryService expiryService;

    public BookingExpiryScheduler(BookingExpiryService expiryService) {
        this.expiryService = expiryService;
    }

    @Scheduled(fixedDelayString = "${protopool.booking.expiry-sweep-ms:60000}")
    public void sweepExpiredBookings() {
        int expired = expiryService.expireDuePendingBookings();
        if (expired > 0) {
            log.info("Scheduled expiry sweep transitioned {} overdue PENDING booking(s) to EXPIRED.", expired);
        }
    }
}
