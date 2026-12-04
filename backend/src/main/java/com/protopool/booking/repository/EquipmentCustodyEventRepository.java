package com.protopool.booking.repository;

import com.protopool.booking.model.EquipmentCustodyEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface EquipmentCustodyEventRepository extends JpaRepository<EquipmentCustodyEvent, Long> {

    @EntityGraph(attributePaths = {"actor", "booking", "equipment"})
    List<EquipmentCustodyEvent> findByBookingIdOrderByCreatedAtAscIdAsc(Long bookingId);

    @EntityGraph(attributePaths = {"actor", "booking", "equipment"})
    @Query("""
            SELECT e FROM EquipmentCustodyEvent e
            WHERE e.booking.owner.id = :ownerId
            ORDER BY e.createdAt DESC, e.id DESC
            """)
    List<EquipmentCustodyEvent> findRecentByOwnerId(@Param("ownerId") Long ownerId, Pageable pageable);

    @EntityGraph(attributePaths = {"actor", "booking", "equipment"})
    List<EquipmentCustodyEvent> findByEquipmentIdOrderByCreatedAtDescIdDesc(Long equipmentId, Pageable pageable);
}
