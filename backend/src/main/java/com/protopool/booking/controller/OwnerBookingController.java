package com.protopool.booking.controller;

import com.protopool.booking.dto.BookingDtos.BookingPageResponse;
import com.protopool.booking.dto.BookingDtos.OwnerBookingSummaryResponse;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.service.BookingService;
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
 * Verified owner and club admin endpoints for viewing incoming rental booking requests.
 * Approval, rejection, cancellation, and handoff mutations are deferred to later Phase 5 steps.
 */
@RestController
@RequestMapping("/api/v1/owner/bookings")
@PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
public class OwnerBookingController {

    private final BookingService bookingService;

    public OwnerBookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @GetMapping
    public ApiResponse<BookingPageResponse> listIncomingBookings(
            @RequestParam(required = false) BookingStatus status,
            @RequestParam(required = false) Long equipmentId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDateTo,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "newest") String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "12") int size,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Owner incoming booking requests retrieved.",
                bookingService.listOwnerIncomingBookings(
                        principal.getName(), status, equipmentId, startDateFrom, endDateTo, q, sort, page, size)
        );
    }

    @GetMapping("/summary")
    public ApiResponse<OwnerBookingSummaryResponse> getSummary(Principal principal) {
        return ApiResponse.ok(
                "Owner booking summary retrieved.",
                bookingService.getOwnerBookingSummary(principal.getName())
        );
    }
}
