package com.protopool.auth.config;

import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Optional environment-driven PLATFORM_ADMIN bootstrapper.
 * Never embeds hardcoded credentials in code; executes only when both
 * PROTOPOOL_ADMIN_EMAIL and PROTOPOOL_ADMIN_PASSWORD are supplied privately.
 */
@Component
public class AdminBootstrapRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String adminName;
    private final String adminEmail;
    private final String adminPassword;

    public AdminBootstrapRunner(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            @Value("${protopool.bootstrap.admin.name:ProtoPool Platform Admin}") String adminName,
            @Value("${protopool.bootstrap.admin.email:}") String adminEmail,
            @Value("${protopool.bootstrap.admin.password:}") String adminPassword
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.adminName = adminName;
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
    }

    @Override
    public void run(String... args) {
        if (adminEmail == null || adminEmail.isBlank() || adminPassword == null || adminPassword.isBlank()) {
            log.info("PLATFORM_ADMIN bootstrap skipped (PROTOPOOL_ADMIN_EMAIL / PROTOPOOL_ADMIN_PASSWORD not configured)");
            return;
        }

        String normalizedEmail = adminEmail.trim().toLowerCase(Locale.ROOT);
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            return;
        }

        if (adminPassword.length() < 8) {
            log.warn("PLATFORM_ADMIN bootstrap skipped: password must be at least 8 characters");
            return;
        }

        User admin = new User();
        admin.setFullName(adminName.trim());
        admin.setEmail(normalizedEmail);
        admin.setPasswordHash(passwordEncoder.encode(adminPassword));
        admin.setRole(Role.PLATFORM_ADMIN);
        admin.setAccountStatus(AccountStatus.ACTIVE);
        admin.setVerificationStatus(VerificationStatus.VERIFIED);
        admin.setInstitutionName("ProtoPool Governance");

        userRepository.save(admin);
        log.info("Bootstrapped PLATFORM_ADMIN account from environment configuration");
    }
}
