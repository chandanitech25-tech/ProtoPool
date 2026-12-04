package com.protopool.booking.controller;

import com.protopool.booking.dto.BookingDtos.AvailabilityResponse;
import com.protopool.booking.dto.BookingDtos.RentalQuoteResponse;
import com.protopool.booking.service.BookingAvailabilityService;
import com.protopool.booking.service.RentalQuotationService;
import com.protopool.common.api.ApiResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.LocalDate;

/**
 * Read-only REST endpoints for date-based availability checks and rental quotations.
 * Booking mutations (creation, approval, cancellation, issue/return) belong to subsequent Phase 5 sub-phases.
 */
@RestController
@RequestMapping("/api/v1/equipment")
public class BookingQueryController {

    private final BookingAvailabilityService availabilityService;
    private final RentalQuotationService quotationService;

    public BookingQueryController(
            BookingAvailabilityService availabilityService,
            RentalQuotationService quotationService
    ) {
        this.availabilityService = availabilityService;
        this.quotationService = quotationService;
    }

    @GetMapping("/{equipmentId}/availability")
    public ApiResponse<AvailabilityResponse> checkAvailability(
            @PathVariable Long equipmentId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "1") int quantity,
            Principal principal
    ) {
        String viewer = principal != null ? principal.getName() : null;
        return ApiResponse.ok(
                "Equipment availability for selected dates",
                availabilityService.checkAvailability(equipmentId, startDate, endDate, quantity, viewer)
        );
    }

    @GetMapping("/{equipmentId}/quote")
    public ApiResponse<RentalQuoteResponse> calculateQuote(
            @PathVariable Long equipmentId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "1") int quantity,
            Principal principal
    ) {
        String viewer = principal != null ? principal.getName() : null;
        return ApiResponse.ok(
                "Rental cost quotation",
                quotationService.calculateQuote(equipmentId, startDate, endDate, quantity, viewer)
        );
    }
}
