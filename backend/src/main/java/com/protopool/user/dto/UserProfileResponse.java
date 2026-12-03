package com.protopool.user.dto;

import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Public-safe representation of a ProtoPool user account (never includes passwordHash).
 */
public record UserProfileResponse(
        Long id,
        String fullName,
        String email,
        Role role,
        AccountStatus accountStatus,
        VerificationStatus verificationStatus,
        boolean privilegedAccessUnlocked,
        String institutionName,
        String phoneNumber,
        String bio,
        BigDecimal trustScore,
        Instant verifiedAt,
        Instant createdAt,
        Instant updatedAt
) {
    public static UserProfileResponse from(User user) {
        return new UserProfileResponse(
                user.getId(),
                user.getFullName(),
                user.getEmail(),
                user.getRole(),
                user.getAccountStatus(),
                user.getVerificationStatus(),
                user.isPrivilegedAccessUnlocked(),
                user.getInstitutionName(),
                user.getPhoneNumber(),
                user.getBio(),
                user.getTrustScore(),
                user.getVerifiedAt(),
                user.getCreatedAt(),
                user.getUpdatedAt()
        );
    }
}
