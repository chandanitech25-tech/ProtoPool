package com.protopool.user.dto;

import com.protopool.user.model.Role;
import com.protopool.user.model.VerificationRequest;
import com.protopool.user.model.VerificationStatus;

import java.time.Instant;

public record VerificationRequestResponse(
        Long id,
        Long userId,
        String applicantName,
        String applicantEmail,
        Role requestedRole,
        String organizationName,
        String documentReference,
        String justificationNotes,
        VerificationStatus status,
        String adminRemarks,
        Long reviewedByUserId,
        Instant submittedAt,
        Instant reviewedAt
) {
    public static VerificationRequestResponse from(VerificationRequest request) {
        return new VerificationRequestResponse(
                request.getId(),
                request.getUser().getId(),
                request.getUser().getFullName(),
                request.getUser().getEmail(),
                request.getRequestedRole(),
                request.getOrganizationName(),
                request.getDocumentReference(),
                request.getJustificationNotes(),
                request.getStatus(),
                request.getAdminRemarks(),
                request.getReviewedByUserId(),
                request.getSubmittedAt(),
                request.getReviewedAt()
        );
    }
}
