package com.protopool.booking.repository;

import com.protopool.booking.model.BookingAssetAssignment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface BookingAssetAssignmentRepository extends JpaRepository<BookingAssetAssignment, Long> {

    @EntityGraph(attributePaths = {"asset", "equipment"})
    List<BookingAssetAssignment> findByBookingIdOrderByIdAsc(Long bookingId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT a FROM BookingAssetAssignment a
            WHERE a.booking.id = :bookingId
              AND a.returnedAt IS NULL
            ORDER BY a.asset.id ASC
            """)
    List<BookingAssetAssignment> findLockedActiveByBookingId(@Param("bookingId") Long bookingId);

    @Query("""
            SELECT COUNT(a) > 0 FROM BookingAssetAssignment a
            WHERE a.asset.id = :assetId
              AND a.returnedAt IS NULL
            """)
    boolean existsActiveAssignmentForAsset(@Param("assetId") Long assetId);
}
