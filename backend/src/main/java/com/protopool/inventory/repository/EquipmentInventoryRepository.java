package com.protopool.inventory.repository;

import com.protopool.inventory.model.EquipmentInventory;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EquipmentInventoryRepository extends JpaRepository<EquipmentInventory, Long> {

    List<EquipmentInventory> findByEquipmentIdIn(Collection<Long> equipmentIds);

    @EntityGraph(attributePaths = {"equipment", "equipment.category", "equipment.owner"})
    Optional<EquipmentInventory> findByEquipmentIdAndEquipmentOwnerId(Long equipmentId, Long ownerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT ei FROM EquipmentInventory ei WHERE ei.equipmentId = :equipmentId AND ei.equipment.owner.id = :ownerId")
    Optional<EquipmentInventory> findLockedForOwner(
            @Param("equipmentId") Long equipmentId,
            @Param("ownerId") Long ownerId
    );

    @EntityGraph(attributePaths = {"equipment", "equipment.category"})
    @Query("SELECT ei FROM EquipmentInventory ei WHERE ei.equipment.owner.id = :ownerId ORDER BY ei.equipmentId DESC")
    List<EquipmentInventory> findAllByOwnerId(@Param("ownerId") Long ownerId);

    @EntityGraph(attributePaths = {"equipment", "equipment.category"})
    @Query("""
            SELECT ei FROM EquipmentInventory ei
            WHERE ei.equipment.owner.id = :ownerId
              AND ei.availableQuantity <= ei.lowStockThreshold
            ORDER BY ei.availableQuantity ASC, ei.equipmentId DESC
            """)
    List<EquipmentInventory> findLowStockByOwnerId(@Param("ownerId") Long ownerId);
}
