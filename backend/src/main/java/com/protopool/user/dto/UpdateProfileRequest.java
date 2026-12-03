package com.protopool.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record UpdateProfileRequest(
        @NotBlank(message = "Full name is required")
        @Size(min = 2, max = 120, message = "Full name must be between 2 and 120 characters")
        String fullName,

        @Size(max = 160, message = "Institution name must be at most 160 characters")
        String institutionName,

        @Pattern(
                regexp = "^$|^[0-9+()\\-\\s]{7,20}$",
                message = "Phone number must be 7-20 digits or valid phone symbols"
        )
        String phoneNumber,

        @Size(max = 500, message = "Bio must be at most 500 characters")
        String bio
) {
}
