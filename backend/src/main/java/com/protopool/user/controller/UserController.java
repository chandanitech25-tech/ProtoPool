package com.protopool.user.controller;

import com.protopool.common.api.ApiResponse;
import com.protopool.user.dto.DashboardSummaryResponse;
import com.protopool.user.dto.SubmitVerificationRequest;
import com.protopool.user.dto.UpdateProfileRequest;
import com.protopool.user.dto.UserProfileResponse;
import com.protopool.user.dto.VerificationRequestResponse;
import com.protopool.user.service.UserService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/users/me")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public ApiResponse<UserProfileResponse> getProfile(Principal principal) {
        return ApiResponse.ok("Profile retrieved", userService.getCurrentProfile(principal.getName()));
    }

    @PutMapping
    public ApiResponse<UserProfileResponse> updateProfile(
            Principal principal, @Valid @RequestBody UpdateProfileRequest request
    ) {
        return ApiResponse.ok("Profile updated", userService.updateCurrentProfile(principal.getName(), request));
    }

    @GetMapping("/dashboard")
    public ApiResponse<DashboardSummaryResponse> dashboard(Principal principal) {
        return ApiResponse.ok("Dashboard summary", userService.getDashboardSummary(principal.getName()));
    }

    @GetMapping("/verification-requests")
    public ApiResponse<List<VerificationRequestResponse>> verificationHistory(Principal principal) {
        return ApiResponse.ok("Verification history", userService.getMyVerificationRequests(principal.getName()));
    }

    @PostMapping("/verification-requests")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<VerificationRequestResponse> submitVerification(
            Principal principal, @Valid @RequestBody SubmitVerificationRequest request
    ) {
        return ApiResponse.ok("Verification request submitted",
                userService.submitVerificationRequest(principal.getName(), request));
    }

    @GetMapping("/privileged-access")
    public ApiResponse<Void> checkPrivilegedAccess(Principal principal) {
        userService.requirePrivilegedVerifiedUser(principal.getName());
        return ApiResponse.ok("Privileged workspace access granted", null);
    }
}
