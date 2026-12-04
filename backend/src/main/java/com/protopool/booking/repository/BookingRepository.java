package com.protopool.booking.repository;

import com.protopool.booking.model.Booking;
import com.protopool.booking.model.BookingStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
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

    @Query("SELECT b.equipment.id FROM Booking b WHERE b.id = :id AND b.owner.id = :ownerId")
    Optional<Long> findEquipmentIdByIdAndOwnerId(@Param("id") Long id, @Param("ownerId") Long ownerId);

    @Query("SELECT b.equipment.id FROM Booking b WHERE b.id = :id AND b.student.id = :studentId")
    Optional<Long> findEquipmentIdByIdAndStudentId(@Param("id") Long id, @Param("studentId") Long studentId);

    @Query("SELECT b.equipment.id FROM Booking b WHERE b.id = :id")
    Optional<Long> findEquipmentIdById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    Optional<Booking> findLockedById(@Param("id") Long id);

    @Query("""
            SELECT b.id FROM Booking b
            WHERE b.status = com.protopool.booking.model.BookingStatus.PENDING
              AND (
                    (b.expiresAt IS NOT NULL AND b.expiresAt <= :now)
                    OR (b.expiresAt IS NULL AND b.requestedAt <= :fallbackCutoff)
                  )
            ORDER BY b.id ASC
            """)
    List<Long> findDuePendingBookingIds(
            @Param("now") Instant now,
            @Param("fallbackCutoff") Instant fallbackCutoff,
            Pageable pageable
    );

    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    @Query("""
            SELECT b FROM Booking b
            WHERE b.owner.id = :ownerId
              AND b.status = com.protopool.booking.model.BookingStatus.CONFIRMED
              AND b.endDate > :today
            ORDER BY b.startDate ASC, b.id ASC
            """)
    List<Booking> findUpcomingConfirmedByOwnerId(
            @Param("ownerId") Long ownerId,
            @Param("today") LocalDate today
    );

    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    @Query("""
            SELECT b FROM Booking b
            WHERE b.owner.id = :ownerId
              AND b.status = com.protopool.booking.model.BookingStatus.PENDING
              AND b.startDate >= :today
              AND b.endDate > :today
            ORDER BY b.startDate ASC, b.id ASC
            """)
    List<Booking> findUpcomingPendingByOwnerId(
            @Param("ownerId") Long ownerId,
            @Param("today") LocalDate today
    );

    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    @Query("""
            SELECT b FROM Booking b
            WHERE b.owner.id = :ownerId
              AND (:equipmentId IS NULL OR b.equipment.id = :equipmentId)
              AND b.status IN :statuses
              AND b.startDate < :toDate
              AND b.endDate > :fromDate
            ORDER BY b.startDate ASC, b.id ASC
            """)
    List<Booking> findOwnerCalendarBookings(
            @Param("ownerId") Long ownerId,
            @Param("equipmentId") Long equipmentId,
            @Param("statuses") Collection<BookingStatus> statuses,
            @Param("fromDate") LocalDate fromDate,
            @Param("toDate") LocalDate toDate
    );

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

    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    @Query("""
            SELECT b FROM Booking b
            WHERE b.owner.id = :ownerId
              AND b.status = com.protopool.booking.model.BookingStatus.ISSUED
              AND b.endDate < :today
            ORDER BY b.endDate ASC, b.id ASC
            """)
    List<Booking> findOverdueIssuedByOwnerId(@Param("ownerId") Long ownerId, @Param("today") LocalDate today);

    @Query("""
            SELECT COUNT(b) FROM Booking b
            WHERE b.student.id = :studentId
              AND b.status = com.protopool.booking.model.BookingStatus.ISSUED
              AND b.endDate < :today
            """)
    long countOverdueIssuedByStudentId(@Param("studentId") Long studentId, @Param("today") LocalDate today);

    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    @Query("""
            SELECT b FROM Booking b
            WHERE b.owner.id = :ownerId
              AND b.status IN :statuses
            ORDER BY b.startDate ASC, b.id ASC
            """)
    List<Booking> findByOwnerIdAndStatusInOrderByStartDateAsc(
            @Param("ownerId") Long ownerId,
            @Param("statuses") Collection<BookingStatus> statuses
    );

    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    List<Booking> findAllByOwnerIdOrderByRequestedAtDescIdDesc(Long ownerId);

    @EntityGraph(attributePaths = {"student", "owner", "equipment", "equipment.category"})
    List<Booking> findByEquipmentIdOrderByStartDateDescIdDesc(Long equipmentId);
}
