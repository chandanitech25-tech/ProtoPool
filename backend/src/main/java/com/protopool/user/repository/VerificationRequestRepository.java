package com.protopool.user.repository;

import com.protopool.user.model.VerificationRequest;
import com.protopool.user.model.VerificationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface VerificationRequestRepository extends JpaRepository<VerificationRequest, Long> {

    @Query("""
            SELECT vr FROM VerificationRequest vr
            JOIN FETCH vr.user
            WHERE (:status IS NULL OR vr.status = :status)
            ORDER BY vr.submittedAt ASC
            """)
    List<VerificationRequest> findAllWithUserByStatus(@Param("status") VerificationStatus status);

    @Query("""
            SELECT vr FROM VerificationRequest vr
            JOIN FETCH vr.user
            WHERE vr.user.id = :userId
            ORDER BY vr.submittedAt DESC
            """)
    List<VerificationRequest> findByUserIdWithUserOrderBySubmittedAtDesc(@Param("userId") Long userId);

    Optional<VerificationRequest> findTopByUserIdOrderBySubmittedAtDesc(Long userId);

    boolean existsByUserIdAndStatus(Long userId, VerificationStatus status);

    long countByStatus(VerificationStatus status);
}
