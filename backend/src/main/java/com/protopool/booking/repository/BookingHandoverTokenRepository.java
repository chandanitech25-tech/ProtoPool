package com.protopool.booking.repository;

import com.protopool.booking.model.BookingHandoverToken;
import com.protopool.booking.model.HandoverTokenPurpose;
import com.protopool.booking.model.HandoverTokenStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BookingHandoverTokenRepository extends JpaRepository<BookingHandoverToken, Long> {

    @EntityGraph(attributePaths = {"booking", "booking.owner", "booking.student", "booking.equipment"})
    Optional<BookingHandoverToken> findByTokenHash(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM BookingHandoverToken t WHERE t.tokenHash = :tokenHash")
    Optional<BookingHandoverToken> findLockedByTokenHash(@Param("tokenHash") String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT t FROM BookingHandoverToken t
            WHERE t.booking.id = :bookingId
              AND t.purpose = :purpose
              AND t.status = :status
            """)
    List<BookingHandoverToken> findLockedByBookingAndPurposeAndStatus(
            @Param("bookingId") Long bookingId,
            @Param("purpose") HandoverTokenPurpose purpose,
            @Param("status") HandoverTokenStatus status
    );

    Optional<BookingHandoverToken> findFirstByBookingIdAndPurposeAndStatusOrderByIdDesc(
            Long bookingId,
            HandoverTokenPurpose purpose,
            HandoverTokenStatus status
    );
}
