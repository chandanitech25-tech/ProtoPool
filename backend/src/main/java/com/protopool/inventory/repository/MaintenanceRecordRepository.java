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

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MaintenanceRecordRepository extends JpaRepository<MaintenanceRecord, Long> {

    @EntityGraph(attributePaths = {"equipment", "asset", "reportedBy", "completedBy"})
    Optional<MaintenanceRecord> findByIdAndEquipmentOwnerId(Long id, Long ownerId);

    public interface MaintenanceLockTarget {
        Long getEquipmentId();
        Long getAssetId();
    }

    @Query("""
            SELECT m.equipment.id AS equipmentId, a.id AS assetId
            FROM MaintenanceRecord m
            LEFT JOIN m.asset a
            WHERE m.id = :id AND m.equipment.owner.id = :ownerId
            """)
    Optional<MaintenanceLockTarget> findLockTargetByIdAndOwnerId(@Param("id") Long id, @Param("ownerId") Long ownerId);

    @EntityGraph(attributePaths = {"equipment", "asset", "reportedBy", "completedBy"})
    Page<MaintenanceRecord> findByEquipmentOwnerIdOrderByReportedAtDescIdDesc(Long ownerId, Pageable pageable);

    @EntityGraph(attributePaths = {"equipment", "asset", "reportedBy", "completedBy"})
    List<MaintenanceRecord> findByEquipmentIdOrderByReportedAtDescIdDesc(Long equipmentId);

    @EntityGraph(attributePaths = {"equipment", "asset", "reportedBy", "completedBy"})
    @Query("SELECT m FROM MaintenanceRecord m WHERE m.equipment.owner.id = :ownerId ORDER BY m.reportedAt DESC, m.id DESC")
    List<MaintenanceRecord> findAllDetailedByOwnerId(@Param("ownerId") Long ownerId);

    @EntityGraph(attributePaths = {"equipment", "asset", "reportedBy", "completedBy"})
    @Query("""
            SELECT m FROM MaintenanceRecord m
            LEFT JOIN m.asset a
            WHERE m.equipment.owner.id = :ownerId
              AND (:equipmentId IS NULL OR m.equipment.id = :equipmentId)
              AND (:status IS NULL OR m.status = :status)
              AND (:pattern IS NULL
                   OR LOWER(m.equipment.name) LIKE :pattern ESCAPE '!'
                   OR LOWER(m.issueDescription) LIKE :pattern ESCAPE '!'
                   OR LOWER(COALESCE(m.resolutionNotes, '')) LIKE :pattern ESCAPE '!'
                   OR LOWER(COALESCE(a.assetCode, '')) LIKE :pattern ESCAPE '!')
            ORDER BY m.reportedAt DESC, m.id DESC
            """)
    Page<MaintenanceRecord> searchOwnerRecords(
            @Param("ownerId") Long ownerId,
            @Param("equipmentId") Long equipmentId,
            @Param("status") MaintenanceStatus status,
            @Param("pattern") String pattern,
            Pageable pageable
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM MaintenanceRecord m WHERE m.id = :id AND m.equipment.owner.id = :ownerId")
    Optional<MaintenanceRecord> findLockedByIdAndOwnerId(@Param("id") Long id, @Param("ownerId") Long ownerId);

    boolean existsByAssetIdAndStatusIn(Long assetId, Collection<MaintenanceStatus> statuses);

    @Query("""
            SELECT COALESCE(SUM(m.quantity), 0)
            FROM MaintenanceRecord m
            WHERE m.equipment.id = :equipmentId
              AND m.asset IS NULL
              AND m.status IN :statuses
            """)
    long sumBulkQuantityByEquipmentIdAndStatusIn(
            @Param("equipmentId") Long equipmentId,
            @Param("statuses") Collection<MaintenanceStatus> statuses
    );

    long countByEquipmentOwnerIdAndStatusIn(Long ownerId, List<MaintenanceStatus> statuses);

    @EntityGraph(attributePaths = {"equipment", "asset", "reportedBy", "completedBy"})
    List<MaintenanceRecord> findByAssetIdOrderByReportedAtDescIdDesc(Long assetId);
}
