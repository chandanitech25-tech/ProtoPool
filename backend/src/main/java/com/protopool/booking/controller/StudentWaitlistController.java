package com.protopool.booking.controller;

import com.protopool.booking.dto.WaitlistDtos.JoinWaitlistRequest;
import com.protopool.booking.dto.WaitlistDtos.WaitlistActionRequest;
import com.protopool.booking.dto.WaitlistDtos.WaitlistConversionResponse;
import com.protopool.booking.dto.WaitlistDtos.WaitlistEntryResponse;
import com.protopool.booking.dto.WaitlistDtos.WaitlistNotificationView;
import com.protopool.booking.dto.WaitlistDtos.WaitlistPageResponse;
import com.protopool.booking.model.WaitlistStatus;
import com.protopool.booking.service.WaitlistService;
import com.protopool.common.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * Authenticated student REST APIs for FIFO waitlist membership, in-app availability notifications,
 * queue departure, and booking conversion.
 */
@RestController
@RequestMapping("/api/v1/waitlist")
public class StudentWaitlistController {

    private final WaitlistService waitlistService;

    public StudentWaitlistController(WaitlistService waitlistService) {
        this.waitlistService = waitlistService;
    }

    @PostMapping
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<WaitlistEntryResponse>> joinWaitlist(
            @Valid @RequestBody JoinWaitlistRequest request,
            Principal principal
    ) {
        WaitlistEntryResponse created = waitlistService.joinWaitlist(principal.getName(), request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("Joined FIFO waitlist queue.", created));
    }

    @GetMapping
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<WaitlistPageResponse> listMyWaitlist(
            @RequestParam(required = false) WaitlistStatus status,
            @RequestParam(required = false) Long equipmentId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDateTo,
            @RequestParam(defaultValue = "newest") String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "12") int size,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Student waitlist entries retrieved.",
                waitlistService.listStudentWaitlist(
                        principal.getName(), status, equipmentId, startDateFrom, endDateTo, sort, page, size)
        );
    }

    @GetMapping("/notifications")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<List<WaitlistNotificationView>> listMyNotifications(
            @RequestParam(defaultValue = "false") boolean includeExpired,
            Principal principal
    ) {
        return ApiResponse.ok(
                "In-app waitlist availability notifications retrieved.",
                waitlistService.listStudentNotifications(principal.getName(), includeExpired)
        );
    }

    @GetMapping("/{waitlistId}")
    public ApiResponse<WaitlistEntryResponse> getEntry(
            @PathVariable Long waitlistId,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Waitlist entry details retrieved.",
                waitlistService.getWaitlistEntry(waitlistId, principal.getName())
        );
    }

    @PostMapping("/{waitlistId}/leave")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<WaitlistEntryResponse> leaveWaitlist(
            @PathVariable Long waitlistId,
            @RequestBody(required = false) WaitlistActionRequest request,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Removed from waitlist queue.",
                waitlistService.leaveWaitlist(waitlistId, principal.getName(), request)
        );
    }

    @DeleteMapping("/{waitlistId}")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<WaitlistEntryResponse> cancelWaitlist(
            @PathVariable Long waitlistId,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Removed from waitlist queue.",
                waitlistService.leaveWaitlist(waitlistId, principal.getName(), null)
        );
    }

    @PostMapping("/{waitlistId}/convert")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<WaitlistConversionResponse>> convertToBooking(
            @PathVariable Long waitlistId,
            @RequestBody(required = false) WaitlistActionRequest request,
            Principal principal
    ) {
        WaitlistConversionResponse converted = waitlistService.convertToBooking(
                waitlistId, principal.getName(), request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("Waitlist notification converted to PENDING booking request.", converted));
    }
}
