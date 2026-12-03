package com.protopool.user.dto;

import jakarta.validation.constraints.Size;

public record VerificationDecisionRequest(
        @Size(max = 500, message = "Admin remarks must be at most 500 characters")
        String remarks
) {
}
