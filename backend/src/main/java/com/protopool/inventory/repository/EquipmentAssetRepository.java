package com.protopool.inventory.repository;

import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.InventoryStatus;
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

public interface EquipmentAssetRepository extends JpaRepository<EquipmentAsset, Long> {

    boolean existsByAssetCodeIgnoreCase(String assetCode);

    List<EquipmentAsset> findByEquipmentIdOrderByIdAsc(Long equipmentId);

    @Query("""
            SELECT a FROM EquipmentAsset a
            WHERE a.equipment.id = :equipmentId
              AND (:status IS NULL OR a.status = :status)
              AND (:q IS NULL OR LOWER(a.assetCode) LIKE :q ESCAPE '!' OR LOWER(COALESCE(a.serialNumber, '')) LIKE :q ESCAPE '!')
            ORDER BY a.id ASC
            """)
    List<EquipmentAsset> searchByEquipment(
            @Param("equipmentId") Long equipmentId,
            @Param("status") InventoryStatus status,
            @Param("q") String queryPattern
    );

    Optional<EquipmentAsset> findByIdAndEquipmentIdAndEquipmentOwnerId(Long id, Long equipmentId, Long ownerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT a FROM EquipmentAsset a
            WHERE a.id = :assetId AND a.equipment.id = :equipmentId AND a.equipment.owner.id = :ownerId
            """)
    Optional<EquipmentAsset> findLockedByIdAndEquipmentIdAndOwnerId(
            @Param("assetId") Long assetId,
            @Param("equipmentId") Long equipmentId,
            @Param("ownerId") Long ownerId
    );

    @EntityGraph(attributePaths = {"equipment"})
    @Query("""
            SELECT a FROM EquipmentAsset a
            WHERE a.equipment.owner.id = :ownerId
              AND (:equipmentId IS NULL OR a.equipment.id = :equipmentId)
              AND (:status IS NULL OR a.status = :status)
              AND (:q IS NULL OR LOWER(a.assetCode) LIKE :q ESCAPE '!' OR LOWER(COALESCE(a.serialNumber, '')) LIKE :q ESCAPE '!')
            ORDER BY a.equipment.id DESC, a.id ASC
            """)
    Page<EquipmentAsset> searchOwnerAssets(
            @Param("ownerId") Long ownerId,
            @Param("equipmentId") Long equipmentId,
            @Param("status") InventoryStatus status,
            @Param("q") String queryPattern,
            Pageable pageable
    );

    long countByEquipmentIdAndStatus(Long equipmentId, InventoryStatus status);

    @EntityGraph(attributePaths = {"equipment", "equipment.category"})
    List<EquipmentAsset> findByEquipmentOwnerIdOrderByEquipmentIdDescIdAsc(Long ownerId);

    @EntityGraph(attributePaths = {"equipment", "equipment.category"})
    Optional<EquipmentAsset> findDetailedByIdAndEquipmentOwnerId(Long id, Long ownerId);
}
