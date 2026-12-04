package com.protopool.booking.repository;

import com.protopool.booking.model.WaitlistEntry;
import com.protopool.booking.model.WaitlistStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface WaitlistQueueRepository extends JpaRepository<WaitlistEntry, Long> {

    /**
     * Deterministic FIFO ordering: joinedAt ASC, then id ASC tie-breaker.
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
}
