package com.protopool.booking.controller;

import com.protopool.booking.dto.WaitlistDtos.OwnerWaitlistSummaryResponse;
import com.protopool.booking.dto.WaitlistDtos.WaitlistPageResponse;
import com.protopool.booking.model.WaitlistStatus;
import com.protopool.booking.service.WaitlistService;
import com.protopool.common.api.ApiResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.LocalDate;

/**
 * Verified owner and club admin overview endpoints for equipment waitlist queues.
 */
@RestController
@RequestMapping("/api/v1/owner/waitlist")
@PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
public class OwnerWaitlistController {

    private final WaitlistService waitlistService;

    public OwnerWaitlistController(WaitlistService waitlistService) {
        this.waitlistService = waitlistService;
    }

    @GetMapping
    public ApiResponse<WaitlistPageResponse> listEquipmentWaitlist(
            @RequestParam(required = false) WaitlistStatus status,
            @RequestParam(required = false) Long equipmentId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDateTo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "12") int size,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Owner equipment waitlist retrieved in FIFO order.",
                waitlistService.listOwnerWaitlist(
                        principal.getName(), status, equipmentId, startDateFrom, endDateTo, page, size)
        );
    }

    @GetMapping("/summary")
    public ApiResponse<OwnerWaitlistSummaryResponse> getSummary(Principal principal) {
        return ApiResponse.ok(
                "Owner waitlist summary retrieved.",
                waitlistService.getOwnerWaitlistSummary(principal.getName())
        );
    }
}
