package com.protopool.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SubmitVerificationRequest(
        @NotBlank(message = "Organization, lab, or club name is required")
        @Size(min = 2, max = 160, message = "Organization name must be between 2 and 160 characters")
        String organizationName,

        @Size(max = 255, message = "Document reference must be at most 255 characters")
        String documentReference,

        @NotBlank(message = "Verification justification notes are required")
        @Size(min = 10, max = 600, message = "Justification notes must be between 10 and 600 characters")
        String justificationNotes
) {
}
