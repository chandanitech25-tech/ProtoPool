package com.protopool.user.repository;

import com.protopool.auth.dto.RegisterRequest;
import com.protopool.auth.service.AuthService;
import com.protopool.user.model.Role;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:identity_constraints;MODE=MySQL;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
class IdentityPersistenceTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired AuthService auth;

    private long registerOwner(String email) {
        var request = new RegisterRequest("Test Owner", email, java.util.UUID.randomUUID().toString(),
                Role.OWNER, "Test Lab", null, "I maintain the robotics laboratory.");
        return auth.register(request).user().id();
    }

    @Test
    @Transactional
    void databaseEnforcesUniqueEmailEvenOutsideTheService() {
        long first = registerOwner("first@example.test");
        registerOwner("second@example.test");
        assertThatThrownBy(() -> jdbc.update("UPDATE users SET email = ? WHERE id = ?", "second@example.test", first))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void databaseRequiresAnExistingApplicantAndExistingReviewers() {
        long owner = registerOwner("foreign-key@example.test");
        assertThatThrownBy(() -> jdbc.update("UPDATE verification_requests SET user_id = -1 WHERE user_id = ?", owner))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE verification_requests SET reviewed_by_user_id = -1 WHERE user_id = ?", owner))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE users SET verified_by_user_id = -1 WHERE id = ?", owner))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rollingBackRegistrationUndoesAccountAndInitialApplicationTogether() {
        String email = "rollback@example.test";
        Long owner = transactions.execute(tx -> {
            long id = registerOwner(email);
            assertThat(requestCount(id)).isEqualTo(1);
            tx.setRollbackOnly();
            return id;
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Long.class, email)).isZero();
        assertThat(requestCount(owner)).isZero();
    }

    private long requestCount(long id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM verification_requests WHERE user_id = ?", Long.class, id);
    }
}
