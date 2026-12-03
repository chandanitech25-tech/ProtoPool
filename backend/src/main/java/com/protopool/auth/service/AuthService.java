package com.protopool.auth.service;

import com.protopool.auth.dto.LoginRequest;
import com.protopool.auth.dto.RegisterRequest;
import com.protopool.common.exception.DuplicateResourceException;
import com.protopool.common.exception.ForbiddenOperationException;
import com.protopool.common.exception.InvalidCredentialsException;
import com.protopool.user.dto.UserProfileResponse;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationRequest;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import com.protopool.user.repository.VerificationRequestRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

/**
 * Handles user registration, credential authentication, privilege escalation guards,
 * and initial owner/club verification submission.
 */
@Service
public class AuthService {

    private final UserRepository userRepository;
    private final VerificationRequestRepository verificationRequestRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final LoginAttemptService loginAttemptService;

    public AuthService(
            UserRepository userRepository,
            VerificationRequestRepository verificationRequestRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            LoginAttemptService loginAttemptService
    ) {
        this.userRepository = userRepository;
        this.verificationRequestRepository = verificationRequestRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.loginAttemptService = loginAttemptService;
    }

    @Transactional
    public AuthResult register(RegisterRequest request) {
        if (request.role() == Role.PLATFORM_ADMIN) {
            throw new ForbiddenOperationException("Self-registration as PLATFORM_ADMIN is not permitted");
        }

        String normalizedEmail = normalizeEmail(request.email());
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new DuplicateResourceException("An account with this email already exists");
        }

        User user = new User();
        user.setFullName(request.fullName().trim());
        user.setEmail(normalizedEmail);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRole(request.role());
        user.setAccountStatus(AccountStatus.ACTIVE);
        user.setInstitutionName(trimToNull(request.institutionName()));
        user.setVerificationStatus(
                request.role() == Role.STUDENT ? VerificationStatus.VERIFIED : VerificationStatus.PENDING
        );

        User savedUser = userRepository.save(user);

        if (savedUser.requiresAdminVerification()) {
            String notes = trimToNull(request.justificationNotes());
            if (notes != null && notes.length() >= 10) {
                VerificationRequest verif = new VerificationRequest();
                verif.setUser(savedUser);
                verif.setRequestedRole(savedUser.getRole());
                verif.setOrganizationName(
                        savedUser.getInstitutionName() != null
                                ? savedUser.getInstitutionName()
                                : savedUser.getFullName()
                );
                verif.setDocumentReference(trimToNull(request.documentReference()));
                verif.setJustificationNotes(notes);
                verif.setStatus(VerificationStatus.PENDING);
                verificationRequestRepository.save(verif);
            }
        }

        String token = jwtService.generateToken(savedUser);
        return new AuthResult(
                UserProfileResponse.from(savedUser),
                token,
                jwtService.getExpirationMs() / 1000L
        );
    }

    @Transactional(readOnly = true)
    public AuthResult login(LoginRequest request, String clientIp) {
        String normalizedEmail = normalizeEmail(request.email());
        String rateKey = (clientIp != null ? clientIp : "unknown") + "|" + normalizedEmail;

        loginAttemptService.checkNotLocked(rateKey);

        User user = userRepository.findByEmailIgnoreCase(normalizedEmail).orElse(null);
        if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            loginAttemptService.recordFailure(rateKey);
            throw new InvalidCredentialsException("Invalid email or password");
        }

        if (user.getAccountStatus() != AccountStatus.ACTIVE) {
            throw new ForbiddenOperationException("Account is suspended or inactive");
        }

        loginAttemptService.recordSuccess(rateKey);
        String token = jwtService.generateToken(user);
        return new AuthResult(
                UserProfileResponse.from(user),
                token,
                jwtService.getExpirationMs() / 1000L
        );
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public record AuthResult(
            UserProfileResponse user,
            String token,
            long expiresInSeconds
    ) {
    }
}
