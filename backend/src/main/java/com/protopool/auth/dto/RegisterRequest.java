package com.protopool.auth.dto;

import com.protopool.user.model.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank(message = "Full name is required")
        @Size(min = 2, max = 120, message = "Full name must be between 2 and 120 characters")
        String fullName,

        @NotBlank(message = "Email is required")
        @Email(message = "Please provide a valid email address")
        @Size(max = 160, message = "Email must be at most 160 characters")
        String email,

        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
        String password,

        @NotNull(message = "Account role is required")
        Role role,

        @Size(max = 160, message = "Institution or lab name must be at most 160 characters")
        String institutionName,

        @Size(max = 255, message = "Document reference must be at most 255 characters")
        String documentReference,

        @Size(max = 600, message = "Verification notes must be at most 600 characters")
        String justificationNotes
) {
}
