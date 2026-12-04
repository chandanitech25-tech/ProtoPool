package com.protopool.booking.controller;

import com.protopool.booking.dto.HandoverDtos.CustodyDetailResponse;
import com.protopool.booking.dto.HandoverDtos.HandoverTokenResponse;
import com.protopool.booking.dto.HandoverDtos.IssueBookingRequest;
import com.protopool.booking.dto.HandoverDtos.OverdueRentalSummary;
import com.protopool.booking.dto.HandoverDtos.OwnerHandoverWorkspaceResponse;
import com.protopool.booking.dto.HandoverDtos.ReturnBookingRequest;
import com.protopool.booking.dto.HandoverDtos.VerifiedHandoverPreviewResponse;
import com.protopool.booking.dto.HandoverDtos.VerifyHandoverTokenRequest;
import com.protopool.booking.service.BookingHandoverService;
import com.protopool.common.api.ApiResponse;
import com.protopool.inventory.dto.InventoryDtos.AssetView;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;
import java.util.Map;

/**
 * REST endpoints for single-use QR handover token generation, owner verification,
 * equipment issue, mandatory return inspection, overdue monitoring, and custody trails.
 */
@RestController
@RequestMapping("/api/v1")
public class BookingHandoverController {

    private final BookingHandoverService handoverService;

    public BookingHandoverController(BookingHandoverService handoverService) {
        this.handoverService = handoverService;
    }

    @PostMapping("/bookings/{bookingId}/pickup-token")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<HandoverTokenResponse> generatePickupToken(
            @PathVariable Long bookingId,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Single-use pickup QR token generated.",
                handoverService.generatePickupToken(bookingId, principal.getName())
        );
    }

    @PostMapping("/bookings/{bookingId}/return-token")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<HandoverTokenResponse> generateReturnToken(
            @PathVariable Long bookingId,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Single-use return QR token generated.",
                handoverService.generateReturnToken(bookingId, principal.getName())
        );
    }

    @GetMapping("/bookings/{bookingId}/custody")
    public ApiResponse<CustodyDetailResponse> getCustodyDetails(
            @PathVariable Long bookingId,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Booking custody details retrieved.",
                handoverService.getCustodyDetails(bookingId, principal.getName())
        );
    }

    @GetMapping("/bookings/overdue-summary")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<Map<String, Long>> getStudentOverdueSummary(Principal principal) {
        return ApiResponse.ok(
                "Student overdue rental summary retrieved.",
                Map.of("overdueCount", handoverService.countStudentOverdueRentals(principal.getName()))
        );
    }

    @PostMapping("/owner/handover/verify-token")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<VerifiedHandoverPreviewResponse> verifyToken(
            @Valid @RequestBody VerifyHandoverTokenRequest request,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Handover verification token checked. Confirm details below before completing handover.",
                handoverService.verifyTokenForOwner(principal.getName(), request)
        );
    }

    @GetMapping("/owner/handover/workspace")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<OwnerHandoverWorkspaceResponse> getOwnerWorkspace(Principal principal) {
        return ApiResponse.ok(
                "Owner handover workspace retrieved.",
                handoverService.getOwnerHandoverWorkspace(principal.getName())
        );
    }

    @GetMapping("/owner/handover/overdue")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<List<OverdueRentalSummary>> getOwnerOverdueRentals(Principal principal) {
        return ApiResponse.ok(
                "Overdue issued rentals retrieved.",
                handoverService.listOwnerOverdueRentals(principal.getName())
        );
    }

    @GetMapping("/owner/bookings/{bookingId}/eligible-assets")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<List<AssetView>> listEligibleAssets(
            @PathVariable Long bookingId,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Eligible physical assets retrieved.",
                handoverService.listEligibleAssetsForBooking(bookingId, principal.getName())
        );
    }

    @PostMapping("/owner/bookings/{bookingId}/issue")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<CustodyDetailResponse> issueEquipment(
            @PathVariable Long bookingId,
            @Valid @RequestBody IssueBookingRequest request,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Equipment issued to student custody.",
                handoverService.issueEquipment(bookingId, principal.getName(), request)
        );
    }

    @PostMapping("/owner/bookings/{bookingId}/return")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<CustodyDetailResponse> returnEquipment(
            @PathVariable Long bookingId,
            @Valid @RequestBody ReturnBookingRequest request,
            Principal principal
    ) {
        return ApiResponse.ok(
                "Equipment return and inspection completed.",
                handoverService.returnEquipment(bookingId, principal.getName(), request)
        );
    }
}
