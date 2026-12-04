package com.protopool.booking.service;

import com.protopool.booking.dto.WaitlistDtos.WaitlistReconcileResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled reconciler that expires overdue waitlist notifications and safely recovers
 * missed promotion evaluations across restarts and multi-instance deployments.
 */
@Component
@ConditionalOnProperty(
        value = "protopool.waitlist.scheduler-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class WaitlistScheduler {

    private static final Logger log = LoggerFactory.getLogger(WaitlistScheduler.class);

    private final WaitlistPromotionService promotionService;

    public WaitlistScheduler(WaitlistPromotionService promotionService) {
        this.promotionService = promotionService;
    }

    @Scheduled(fixedDelayString = "${protopool.waitlist.reconcile-sweep-ms:60000}")
    public void reconcileWaitlist() {
        WaitlistReconcileResponse summary = promotionService.reconcileAndExpireAll();
        if (summary.expiredCount() > 0 || summary.notifiedCount() > 0) {
            log.info("Waitlist reconciliation completed: expired={}, notified={}",
                    summary.expiredCount(), summary.notifiedCount());
        }
    }
}
