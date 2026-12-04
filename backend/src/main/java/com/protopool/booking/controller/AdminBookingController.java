package com.protopool.booking.controller;

import com.protopool.booking.dto.BookingDtos.ExpirySweepResponse;
import com.protopool.booking.service.BookingExpiryService;
import com.protopool.common.api.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administrative operational endpoint for manually triggering pending booking expiry sweeps.
 */
@RestController
@RequestMapping("/api/v1/admin/bookings")
@PreAuthorize("hasRole('PLATFORM_ADMIN')")
public class AdminBookingController {

    private final BookingExpiryService expiryService;

    public AdminBookingController(BookingExpiryService expiryService) {
        this.expiryService = expiryService;
    }

    @PostMapping("/expire-pending")
    public ApiResponse<ExpirySweepResponse> expireOverduePendingBookings() {
        int expired = expiryService.expireDuePendingBookings();
        return ApiResponse.ok(
                "Pending booking expiry sweep completed.",
                new ExpirySweepResponse(expired)
        );
    }
}
