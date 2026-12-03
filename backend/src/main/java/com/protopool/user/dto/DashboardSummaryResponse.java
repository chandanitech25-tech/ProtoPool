package com.protopool.user.dto;

import com.protopool.user.model.Role;
import com.protopool.user.model.VerificationStatus;

import java.util.List;

/**
 * Role-specific dashboard summary returned to authenticated ProtoPool users.
 */
public record DashboardSummaryResponse(
        UserProfileResponse profile,
        String roleTitle,
        boolean privilegedFeaturesEnabled,
        String verificationGuidance,
        List<String> availableCapabilities,
        AdminStats adminStats
) {
    public record AdminStats(
            long totalUsers,
            long pendingVerifications,
            long verifiedUsers,
            long rejectedVerifications
    ) {
    }
}
