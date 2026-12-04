package com.protopool.booking.controller;

import com.protopool.booking.dto.BookingDtos.BookingPageResponse;
import com.protopool.booking.dto.BookingDtos.BookingResponse;
import com.protopool.booking.dto.BookingDtos.CancelBookingRequest;
import com.protopool.booking.dto.BookingDtos.CreateBookingRequest;
import com.protopool.booking.model.BookingStatus;
import com.protopool.booking.service.BookingService;
import com.protopool.common.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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

/**
 * Authenticated booking endpoints for students and isolated single-booking detail lookups.
 */
@RestController
@RequestMapping("/api/v1/bookings")
public class StudentBookingController {

    private final BookingService bookingService;

    public StudentBookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @PostMapping
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<BookingResponse>> createBooking(
            @Valid @RequestBody CreateBookingRequest request,
            Principal principal
    ) {
        BookingResponse created = bookingService.createBooking(principal.getName(), request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("Booking request submitted in PENDING state.", created));
    }

    @GetMapping
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<BookingPageResponse> listMyBookings(
            @RequestParam(required = false) BookingStatus status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDateTo,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "newest") String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "12") int size,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Student bookings retrieved.",
                bookingService.listStudentBookings(
                        principal.getName(), status, startDateFrom, endDateTo, q, sort, page, size)
        );
    }

    @GetMapping("/reference/{bookingReference}")
    public ApiResponse<BookingResponse> getByReference(
            @PathVariable String bookingReference,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Booking details retrieved.",
                bookingService.getBookingByReference(bookingReference, principal.getName())
        );
    }

    @GetMapping("/{bookingId}")
    public ApiResponse<BookingResponse> getById(
            @PathVariable Long bookingId,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Booking details retrieved.",
                bookingService.getBookingById(bookingId, principal.getName())
        );
    }

    @PostMapping("/{bookingId}/cancel")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<BookingResponse> cancelMyBooking(
            @PathVariable Long bookingId,
            @Valid @RequestBody(required = false) CancelBookingRequest request,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Booking cancelled.",
                bookingService.cancelByStudent(bookingId, principal.getName(), request)
        );
    }
}
