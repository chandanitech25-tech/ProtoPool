package com.protopool.user.service;

import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.DuplicateResourceException;
import com.protopool.common.exception.ForbiddenOperationException;
import com.protopool.common.exception.ResourceNotFoundException;
import com.protopool.user.dto.DashboardSummaryResponse;
import com.protopool.user.dto.DashboardSummaryResponse.AdminStats;
import com.protopool.user.dto.SubmitVerificationRequest;
import com.protopool.user.dto.UpdateProfileRequest;
import com.protopool.user.dto.UserProfileResponse;
import com.protopool.user.dto.VerificationRequestResponse;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationRequest;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import com.protopool.user.repository.VerificationRequestRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Core service for user profiles, account verification submissions, and admin vetting.
 */
@Service
public class UserService {

    private final UserRepository userRepository;
    private final VerificationRequestRepository verificationRequestRepository;

    public UserService(
            UserRepository userRepository,
            VerificationRequestRepository verificationRequestRepository
    ) {
        this.userRepository = userRepository;
        this.verificationRequestRepository = verificationRequestRepository;
    }

    @Transactional(readOnly = true)
    public User getUserByEmail(String email) {
        return userRepository.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User account not found"));
    }

    @Transactional(readOnly = true)
    public UserProfileResponse getCurrentProfile(String email) {
        return UserProfileResponse.from(getUserByEmail(email));
    }

    @Transactional
    public UserProfileResponse updateCurrentProfile(String email, UpdateProfileRequest request) {
        User user = getUserByEmail(email);
        user.setFullName(request.fullName().trim());
        user.setInstitutionName(trimToNull(request.institutionName()));
        user.setPhoneNumber(trimToNull(request.phoneNumber()));
        user.setBio(trimToNull(request.bio()));

        User saved = userRepository.save(user);
        return UserProfileResponse.from(saved);
    }

    @Transactional
    public VerificationRequestResponse submitVerificationRequest(
            String email,
            SubmitVerificationRequest request
    ) {
        User user = getUserByEmail(email);

        if (!user.requiresAdminVerification()) {
            throw new BadRequestException("Only OWNER or CLUB_ADMIN accounts require administrative verification");
        }
        if (user.getVerificationStatus() == VerificationStatus.VERIFIED) {
            throw new BadRequestException("Your account is already verified");
        }
        if (verificationRequestRepository.existsByUserIdAndStatus(user.getId(), VerificationStatus.PENDING)) {
            throw new DuplicateResourceException("A pending verification request is already under review");
        }

        user.setVerificationStatus(VerificationStatus.PENDING);
        userRepository.save(user);

        VerificationRequest entity = new VerificationRequest();
        entity.setUser(user);
        entity.setRequestedRole(user.getRole());
        entity.setOrganizationName(request.organizationName().trim());
        entity.setDocumentReference(trimToNull(request.documentReference()));
        entity.setJustificationNotes(request.justificationNotes().trim());
        entity.setStatus(VerificationStatus.PENDING);

        return VerificationRequestResponse.from(verificationRequestRepository.save(entity));
    }

    @Transactional(readOnly = true)
    public List<VerificationRequestResponse> getMyVerificationRequests(String email) {
        User user = getUserByEmail(email);
        return verificationRequestRepository.findByUserIdWithUserOrderBySubmittedAtDesc(user.getId())
                .stream()
                .map(VerificationRequestResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<VerificationRequestResponse> listVerificationRequests(VerificationStatus status) {
        return verificationRequestRepository.findAllWithUserByStatus(status)
                .stream()
                .map(VerificationRequestResponse::from)
                .toList();
    }

    @Transactional
    public VerificationRequestResponse approveVerification(
            Long requestId,
            String adminEmail,
            String remarks
    ) {
        User admin = requireAdmin(adminEmail);
        VerificationRequest request = verificationRequestRepository.findById(requestId)
                .orElseThrow(() -> new ResourceNotFoundException("Verification request not found"));

        if (request.getStatus() != VerificationStatus.PENDING) {
            throw new BadRequestException("Only PENDING verification requests can be approved");
        }

        Instant now = Instant.now();
        request.setStatus(VerificationStatus.VERIFIED);
        request.setAdminRemarks(trimToNull(remarks) != null ? remarks.trim() : "Approved by platform administrator");
        request.setReviewedByUserId(admin.getId());
        request.setReviewedAt(now);

        User targetUser = request.getUser();
        targetUser.setVerificationStatus(VerificationStatus.VERIFIED);
        targetUser.setVerifiedByUserId(admin.getId());
        targetUser.setVerifiedAt(now);
        userRepository.save(targetUser);

        return VerificationRequestResponse.from(verificationRequestRepository.save(request));
    }

    @Transactional
    public VerificationRequestResponse rejectVerification(
            Long requestId,
            String adminEmail,
            String remarks
    ) {
        User admin = requireAdmin(adminEmail);
        VerificationRequest request = verificationRequestRepository.findById(requestId)
                .orElseThrow(() -> new ResourceNotFoundException("Verification request not found"));

        if (request.getStatus() != VerificationStatus.PENDING) {
            throw new BadRequestException("Only PENDING verification requests can be rejected");
        }
        String reason = trimToNull(remarks);
        if (reason == null) {
            throw new BadRequestException("Rejection remarks are required so the applicant knows what to fix");
        }

        Instant now = Instant.now();
        request.setStatus(VerificationStatus.REJECTED);
        request.setAdminRemarks(reason);
        request.setReviewedByUserId(admin.getId());
        request.setReviewedAt(now);

        User targetUser = request.getUser();
        targetUser.setVerificationStatus(VerificationStatus.REJECTED);
        targetUser.setVerifiedAt(null);
        targetUser.setVerifiedByUserId(null);
        userRepository.save(targetUser);

        return VerificationRequestResponse.from(verificationRequestRepository.save(request));
    }

    @Transactional(readOnly = true)
    public User requirePrivilegedVerifiedUser(String email) {
        User user = getUserByEmail(email);
        if (user.getRole() != Role.OWNER
                && user.getRole() != Role.CLUB_ADMIN
                && user.getRole() != Role.PLATFORM_ADMIN) {
            throw new ForbiddenOperationException("Access denied: owner, club admin, or platform admin role required");
        }
        if (!user.isPrivilegedAccessUnlocked()) {
            throw new ForbiddenOperationException(
                    "Account verification required before accessing owner or club privileged functionality"
            );
        }
        return user;
    }

    @Transactional(readOnly = true)
    public DashboardSummaryResponse getDashboardSummary(String email) {
        User user = getUserByEmail(email);
        UserProfileResponse profile = UserProfileResponse.from(user);
        boolean unlocked = user.isPrivilegedAccessUnlocked();

        String roleTitle = switch (user.getRole()) {
            case STUDENT -> "Engineering Student Workspace";
            case OWNER -> "Verified Equipment Owner Console";
            case CLUB_ADMIN -> "College & Robotics Club Hub";
            case PLATFORM_ADMIN -> "Platform Governance & Trust Center";
        };

        String guidance = switch (user.getRole()) {
            case STUDENT -> "Your student account is active. Profile management is ready now; marketplace borrowing arrives in Phase 3.";
            case OWNER, CLUB_ADMIN -> switch (user.getVerificationStatus()) {
                case PENDING -> "Administrative verification is pending. Submit or review your verification details to unlock inventory publishing.";
                case REJECTED -> "Your verification request was rejected. Review admin remarks and submit an updated verification request.";
                case VERIFIED -> "Your account is verified. Privileged owner/club workspace checks are unlocked for Phase 3 inventory.";
            };
            case PLATFORM_ADMIN -> "You have administrative authority to inspect pending owner and club verification queues.";
        };

        List<String> capabilities = switch (user.getRole()) {
            case STUDENT -> List.of(
                    "Manage personal profile & academic affiliation",
                    "View account trust score & session security status",
                    "Phase 3+: Browse equipment, check COA compatibility & book kits"
            );
            case OWNER, CLUB_ADMIN -> unlocked
                    ? List.of(
                            "Privileged hardware custodian access UNLOCKED",
                            "Manage organization profile & verified badge",
                            "Phase 3+: Publish equipment listings & QR inventory tags"
                    )
                    : List.of(
                            "Manage profile details",
                            "Submit / track verification request",
                            "Inventory publishing LOCKED until admin verification"
                    );
            case PLATFORM_ADMIN -> List.of(
                    "Review pending OWNER & CLUB_ADMIN verification requests",
                    "Approve or reject institutional & hardware custodian accounts",
                    "Monitor platform verification metrics"
            );
        };

        AdminStats adminStats = null;
        if (user.getRole() == Role.PLATFORM_ADMIN) {
            adminStats = new AdminStats(
                    userRepository.count(),
                    verificationRequestRepository.countByStatus(VerificationStatus.PENDING),
                    userRepository.findByVerificationStatusOrderByCreatedAtDesc(VerificationStatus.VERIFIED).size(),
                    verificationRequestRepository.countByStatus(VerificationStatus.REJECTED)
            );
        }

        return new DashboardSummaryResponse(
                profile,
                roleTitle,
                unlocked,
                guidance,
                capabilities,
                adminStats
        );
    }

    private User requireAdmin(String adminEmail) {
        User admin = getUserByEmail(adminEmail);
        if (admin.getRole() != Role.PLATFORM_ADMIN) {
            throw new ForbiddenOperationException("Platform administrator privileges required");
        }
        return admin;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
