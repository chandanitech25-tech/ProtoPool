package com.protopool.user.model;

/**
 * Administrative verification state for privileged roles (OWNER, CLUB_ADMIN).
 */
public enum VerificationStatus {
    PENDING,
    VERIFIED,
    REJECTED
}
