package com.protopool.booking.repository;

import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface BookingRepository extends JpaRepository<Booking, Long>, JpaSpecificationExecutor<Booking> {

    Optional<Booking> findByBookingReference(String bookingReference);

    boolean existsByBookingReference(String bookingReference);

    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    Optional<Booking> findDetailedById(@Param("id") Long id);

    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    @Query("SELECT b FROM Booking b WHERE UPPER(b.bookingReference) = UPPER(:bookingReference)")
    Optional<Booking> findDetailedByBookingReference(@Param("bookingReference") String bookingReference);

    @Override
    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    Page<Booking> findAll(Specification<Booking> spec, Pageable pageable);

    @Query("""
            SELECT COUNT(b) > 0 FROM Booking b
            WHERE b.student.id = :studentId
              AND b.equipment.id = :equipmentId
              AND b.startDate = :startDate
              AND b.endDate = :endDate
              AND b.status IN :activeStatuses
            """)
    boolean existsActiveDuplicateForWindow(
            @Param("studentId") Long studentId,
            @Param("equipmentId") Long equipmentId,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate,
            @Param("activeStatuses") Collection<BookingStatus> activeStatuses
    );

    @Query("""
            SELECT b.status, COUNT(b), COALESCE(SUM(b.totalEstimatedAmount), 0)
            FROM Booking b
            WHERE b.owner.id = :ownerId
            GROUP BY b.status
            """)
    List<Object[]> summarizeByOwnerId(@Param("ownerId") Long ownerId);

    /**
     * Retrieves only capacity-consuming bookings (CONFIRMED, ISSUED) that either
     * overlap [reqStart, reqEnd) OR are currently ISSUED and overdue (endDate < today).
     * Excludes PENDING, CANCELLED, REJECTED, EXPIRED, and RETURNED in SQL.
     */
    @Query("""
            SELECT b FROM Booking b
            WHERE b.equipment.id = :equipmentId
              AND (
                    (b.status IN :capacityStatuses AND b.startDate < :reqEnd AND b.endDate > :reqStart)
                    OR (b.status = com.protopool.booking.model.BookingStatus.ISSUED AND b.endDate < :today)
                  )
            ORDER BY b.startDate ASC, b.endDate ASC, b.id ASC
            """)
    List<Booking> findRelevantCapacityBookings(
            @Param("equipmentId") Long equipmentId,
            @Param("capacityStatuses") List<BookingStatus> capacityStatuses,
            @Param("reqStart") LocalDate reqStart,
            @Param("reqEnd") LocalDate reqEnd,
            @Param("today") LocalDate today
    );

    @Query("""
            SELECT COALESCE(SUM(b.requestedQuantity), 0)
            FROM Booking b
            WHERE b.equipment.id = :equipmentId
              AND b.status = com.protopool.booking.model.BookingStatus.ISSUED
            """)
    long sumIssuedQuantityByEquipmentId(@Param("equipmentId") Long equipmentId);
}
