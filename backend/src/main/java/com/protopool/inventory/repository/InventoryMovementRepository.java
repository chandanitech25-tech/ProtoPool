package com.protopool.inventory.repository;

import com.protopool.inventory.model.InventoryMovement;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InventoryMovementRepository extends JpaRepository<InventoryMovement, Long> {

    @EntityGraph(attributePaths = {"equipment", "asset", "performedBy"})
    Page<InventoryMovement> findByEquipmentIdOrderByCreatedAtDescIdDesc(Long equipmentId, Pageable pageable);

    @EntityGraph(attributePaths = {"equipment", "asset", "performedBy"})
    Page<InventoryMovement> findByEquipmentOwnerIdOrderByCreatedAtDescIdDesc(Long ownerId, Pageable pageable);

    long countByEquipmentId(Long equipmentId);
}
