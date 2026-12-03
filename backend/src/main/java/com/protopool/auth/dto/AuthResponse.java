package com.protopool.auth.dto;

import com.protopool.user.dto.UserProfileResponse;

/**
 * Authentication response returned after sign-in or registration.
 * JWT is delivered strictly via HttpOnly cookie rather than response body storage.
 */
public record AuthResponse(
        UserProfileResponse user,
        String authMethod,
        long expiresInSeconds
) {
}
