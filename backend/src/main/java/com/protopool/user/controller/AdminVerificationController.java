package com.protopool.user.controller;

import com.protopool.common.api.ApiResponse;
import com.protopool.user.dto.VerificationDecisionRequest;
import com.protopool.user.dto.VerificationRequestResponse;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.service.UserService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/verification-requests")
@PreAuthorize("hasRole('PLATFORM_ADMIN')")
public class AdminVerificationController {

    private final UserService userService;

    public AdminVerificationController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public ApiResponse<List<VerificationRequestResponse>> list(@RequestParam(required = false) VerificationStatus status) {
        return ApiResponse.ok("Verification requests", userService.listVerificationRequests(status));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<VerificationRequestResponse> approve(
            @PathVariable Long id, Principal principal, @Valid @RequestBody(required = false) VerificationDecisionRequest decision
    ) {
        return ApiResponse.ok("Verification approved",
                userService.approveVerification(id, principal.getName(), decision == null ? null : decision.remarks()));
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<VerificationRequestResponse> reject(
            @PathVariable Long id, Principal principal, @Valid @RequestBody VerificationDecisionRequest decision
    ) {
        return ApiResponse.ok("Verification rejected",
                userService.rejectVerification(id, principal.getName(), decision.remarks()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> invalidParameter(MethodArgumentTypeMismatchException ex) {
        return ApiResponse.error("Invalid value for " + ex.getName(), null);
    }
}
