package com.protopool.booking.repository;

import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistStatus;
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

public interface WaitlistQueueRepository
        extends JpaRepository<WaitlistEntry, Long>, JpaSpecificationExecutor<WaitlistEntry> {

    @EntityGraph(attributePaths = {"student", "equipment", "equipment.owner", "equipment.category"})
    @Query("SELECT w FROM WaitlistEntry w WHERE w.id = :id")
    Optional<WaitlistEntry> findDetailedById(@Param("id") Long id);

    @Query("SELECT w.equipment.id FROM WaitlistEntry w WHERE w.id = :id AND w.student.id = :studentId")
    Optional<Long> findEquipmentIdByIdAndStudentId(@Param("id") Long id, @Param("studentId") Long studentId);

    @Query("SELECT w.equipment.id FROM WaitlistEntry w WHERE w.id = :id")
    Optional<Long> findEquipmentIdById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM WaitlistEntry w WHERE w.id = :id")
    Optional<WaitlistEntry> findLockedById(@Param("id") Long id);

    @Override
    @EntityGraph(attributePaths = {"student", "equipment", "equipment.owner", "equipment.category"})
    Page<WaitlistEntry> findAll(Specification<WaitlistEntry> spec, Pageable pageable);

    boolean existsByStudentIdAndEquipmentIdAndStartDateAndEndDateAndStatusIn(
            Long studentId,
            Long equipmentId,
            LocalDate startDate,
            LocalDate endDate,
            Collection<WaitlistStatus> statuses
    );

    /**
     * Deterministic FIFO ordering: joinedAt ASC, then id ASC tie-breaker (backed by idx_waitlist_fifo).
     */
    @Query("""
            SELECT w FROM WaitlistEntry w
            WHERE w.equipment.id = :equipmentId
              AND w.status = :status
            ORDER BY w.joinedAt ASC, w.id ASC
            """)
    List<WaitlistEntry> findFifoQueueByEquipmentAndStatus(
            @Param("equipmentId") Long equipmentId,
            @Param("status") WaitlistStatus status
    );

    @Query("""
            SELECT w.id FROM WaitlistEntry w
            WHERE w.equipment.id = :equipmentId
              AND w.status = com.protopool.booking.model.WaitlistStatus.WAITING
            ORDER BY w.joinedAt ASC, w.id ASC
            """)
    List<Long> findFirstWaitingIdsByEquipmentId(
            @Param("equipmentId") Long equipmentId,
            Pageable pageable
    );

    @Query("""
            SELECT w FROM WaitlistEntry w
            WHERE w.equipment.id = :equipmentId
              AND w.status = com.protopool.booking.model.WaitlistStatus.WAITING
              AND w.startDate < :windowEnd
              AND w.endDate > :windowStart
            ORDER BY w.joinedAt ASC, w.id ASC
            """)
    List<WaitlistEntry> findOverlappingWaitingFifo(
            @Param("equipmentId") Long equipmentId,
            @Param("windowStart") LocalDate windowStart,
            @Param("windowEnd") LocalDate windowEnd
    );

    @Query("""
            SELECT COUNT(w) FROM WaitlistEntry w
            WHERE w.equipment.id = :equipmentId
              AND w.status = com.protopool.booking.model.WaitlistStatus.WAITING
              AND (w.joinedAt < :joinedAt OR (w.joinedAt = :joinedAt AND w.id <= :entryId))
            """)
    long countWaitingPosition(
            @Param("equipmentId") Long equipmentId,
            @Param("joinedAt") Instant joinedAt,
            @Param("entryId") Long entryId
    );

    @Query("""
            SELECT COUNT(w) > 0 FROM WaitlistEntry w
            WHERE w.equipment.id = :equipmentId
              AND w.status = com.protopool.booking.model.WaitlistStatus.NOTIFIED
              AND w.expiresAt > :now
            """)
    boolean existsOpenNotificationForEquipment(
            @Param("equipmentId") Long equipmentId,
            @Param("now") Instant now
    );

    @EntityGraph(attributePaths = {"equipment", "equipment.owner", "equipment.category"})
    @Query("""
            SELECT w FROM WaitlistEntry w
            WHERE w.student.id = :studentId
              AND w.status = com.protopool.booking.model.WaitlistStatus.NOTIFIED
            ORDER BY w.notifiedAt DESC, w.id DESC
            """)
    List<WaitlistEntry> findNotifiedByStudentId(@Param("studentId") Long studentId);

    @Query("""
            SELECT DISTINCT w.equipment.id FROM WaitlistEntry w
            WHERE (w.status = com.protopool.booking.model.WaitlistStatus.NOTIFIED
                   AND (w.expiresAt <= :now OR w.startDate < :today))
               OR (w.status = com.protopool.booking.model.WaitlistStatus.WAITING
                   AND w.startDate < :today)
            ORDER BY w.equipment.id ASC
            """)
    List<Long> findEquipmentIdsWithDueWaitlistExpiries(
            @Param("now") Instant now,
            @Param("today") LocalDate today,
            Pageable pageable
    );

    @Query("""
            SELECT DISTINCT w.equipment.id FROM WaitlistEntry w
            WHERE w.status = com.protopool.booking.model.WaitlistStatus.WAITING
              AND w.startDate >= :today
            ORDER BY w.equipment.id ASC
            """)
    List<Long> findEquipmentIdsWithWaitingEntries(
            @Param("today") LocalDate today,
            Pageable pageable
    );

    @Query("""
            SELECT w FROM WaitlistEntry w
            WHERE w.equipment.id = :equipmentId
              AND (
                    (w.status = com.protopool.booking.model.WaitlistStatus.NOTIFIED
                     AND (w.expiresAt <= :now OR w.startDate < :today))
                    OR (w.status = com.protopool.booking.model.WaitlistStatus.WAITING
                        AND w.startDate < :today)
                  )
            ORDER BY w.id ASC
            """)
    List<WaitlistEntry> findExpiredCandidatesForEquipment(
            @Param("equipmentId") Long equipmentId,
            @Param("now") Instant now,
            @Param("today") LocalDate today
    );

    @Query("""
            SELECT w.equipment.id, w.equipment.name, w.status, COUNT(w)
            FROM WaitlistEntry w
            WHERE w.equipment.owner.id = :ownerId
            GROUP BY w.equipment.id, w.equipment.name, w.status
            ORDER BY w.equipment.id ASC
            """)
    List<Object[]> summarizeByOwnerId(@Param("ownerId") Long ownerId);

    @EntityGraph(attributePaths = {"student", "equipment", "equipment.category"})
    List<WaitlistEntry> findByEquipmentOwnerIdOrderByJoinedAtDescIdDesc(Long ownerId);
}
