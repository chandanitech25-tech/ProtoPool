package com.protopool.booking.controller;

import com.protopool.booking.dto.BookingDtos.ApproveBookingRequest;
import com.protopool.booking.dto.BookingDtos.BookingConflictView;
import com.protopool.booking.dto.BookingDtos.BookingPageResponse;
import com.protopool.booking.dto.BookingDtos.BookingResponse;
import com.protopool.booking.dto.BookingDtos.CancelBookingRequest;
import com.protopool.booking.dto.BookingDtos.OwnerBookingSummaryResponse;
import com.protopool.booking.dto.BookingDtos.OwnerCalendarResponse;
import com.protopool.booking.dto.BookingDtos.OwnerConflictReportResponse;
import com.protopool.booking.dto.BookingDtos.RejectBookingRequest;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.service.BookingService;
import com.protopool.common.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;

/**
 * Verified owner and club admin endpoints for viewing and acting on rental booking requests
 * (confirmation, rejection, owner cancellation, summary counts, and physical stock conflict alerts).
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

    @GetMapping("/conflicts")
    public ApiResponse<List<BookingConflictView>> getConflicts(Principal principal) {
        return ApiResponse.ok(
                "Owner booking capacity conflicts retrieved.",
                bookingService.listOwnerBookingConflicts(principal.getName())
        );
    }

    @GetMapping("/conflict-report")
    public ApiResponse<OwnerConflictReportResponse> getConflictReport(Principal principal) {
        return ApiResponse.ok(
                "Owner booking and capacity conflict report retrieved.",
                bookingService.getOwnerConflictReport(principal.getName())
        );
    }

    @GetMapping("/calendar")
    public ApiResponse<OwnerCalendarResponse> getCalendar(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long equipmentId,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Owner reservation calendar retrieved.",
                bookingService.getOwnerCalendar(principal.getName(), from, to, equipmentId)
        );
    }

    @PostMapping("/{bookingId}/approve")
    public ApiResponse<BookingResponse> approveBooking(
            @PathVariable Long bookingId,
            @Valid @RequestBody(required = false) ApproveBookingRequest request,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Booking confirmed.",
                bookingService.approveBooking(bookingId, principal.getName(), request)
        );
    }

    @PostMapping("/{bookingId}/reject")
    public ApiResponse<BookingResponse> rejectBooking(
            @PathVariable Long bookingId,
            @Valid @RequestBody RejectBookingRequest request,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Booking rejected.",
                bookingService.rejectBooking(bookingId, principal.getName(), request)
        );
    }

    @PostMapping("/{bookingId}/cancel")
    public ApiResponse<BookingResponse> cancelBooking(
            @PathVariable Long bookingId,
            @Valid @RequestBody(required = false) CancelBookingRequest request,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Booking cancelled by owner.",
                bookingService.cancelByOwner(bookingId, principal.getName(), request)
        );
    }
}
