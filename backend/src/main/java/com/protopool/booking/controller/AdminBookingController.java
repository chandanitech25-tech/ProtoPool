package com.protopool.booking.controller;

import com.protopool.booking.dto.BookingDtos.ExpirySweepResponse;
import com.protopool.booking.dto.WaitlistDtos.WaitlistReconcileResponse;
import com.protopool.booking.service.BookingExpiryService;
import com.protopool.booking.service.WaitlistPromotionService;
import com.protopool.common.api.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administrative operational endpoints for booking expiry sweeps and waitlist reconciliation.
 */
@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('PLATFORM_ADMIN')")
public class AdminBookingController {

    private final BookingExpiryService expiryService;
    private final WaitlistPromotionService waitlistPromotionService;

    public AdminBookingController(
            BookingExpiryService expiryService,
            WaitlistPromotionService waitlistPromotionService
    ) {
        this.expiryService = expiryService;
        this.waitlistPromotionService = waitlistPromotionService;
    }

    @PostMapping("/bookings/expire-pending")
    public ApiResponse<ExpirySweepResponse> expireOverduePendingBookings() {
        int expired = expiryService.expireDuePendingBookings();
        return ApiResponse.ok(
                "Pending booking expiry sweep completed.",
                new ExpirySweepResponse(expired)
        );
    }

    @PostMapping("/waitlist/reconcile")
    public ApiResponse<WaitlistReconcileResponse> reconcileWaitlist() {
        return ApiResponse.ok(
                "Waitlist expiration and promotion reconciliation completed.",
                waitlistPromotionService.reconcileAndExpireAll()
        );
    }
}
