package com.protopool.inventory.repository;

import com.protopool.inventory.model.MaintenanceRecord;
import com.protopool.inventory.model.MaintenanceStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MaintenanceRecordRepository extends JpaRepository<MaintenanceRecord, Long> {

    @EntityGraph(attributePaths = {"equipment", "asset", "reportedBy", "completedBy"})
    Page<MaintenanceRecord> findByEquipmentOwnerIdOrderByReportedAtDescIdDesc(Long ownerId, Pageable pageable);

    @EntityGraph(attributePaths = {"equipment", "asset", "reportedBy", "completedBy"})
    List<MaintenanceRecord> findByEquipmentIdOrderByReportedAtDescIdDesc(Long equipmentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM MaintenanceRecord m WHERE m.id = :id AND m.equipment.owner.id = :ownerId")
    Optional<MaintenanceRecord> findLockedByIdAndOwnerId(@Param("id") Long id, @Param("ownerId") Long ownerId);

    long countByEquipmentOwnerIdAndStatusIn(Long ownerId, List<MaintenanceStatus> statuses);
}
