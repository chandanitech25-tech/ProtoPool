package com.protopool.booking.model;

/**
 * Single-use token lifecycle enforcing atomic consumption and revocation.
 */
public enum HandoverTokenStatus {
    ACTIVE,
    CONSUMED,
    REVOKED,
    EXPIRED
}
