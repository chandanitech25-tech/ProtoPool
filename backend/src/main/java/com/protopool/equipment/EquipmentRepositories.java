package com.protopool.equipment;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

interface Categories extends JpaRepository<EquipmentCategory,Long> {
    List<EquipmentCategory> findAllByOrderByNameAsc();
    Optional<EquipmentCategory> findByName(String name);
}

interface Listings extends JpaRepository<EquipmentListing,Long>, JpaSpecificationExecutor<EquipmentListing> {
    @Override @EntityGraph(attributePaths = {"owner","category"})
    Optional<EquipmentListing> findById(Long id);

    @Override @EntityGraph(attributePaths = {"owner","category"})
    Page<EquipmentListing> findAll(Specification<EquipmentListing> spec, Pageable pageable);

    @EntityGraph(attributePaths = {"owner","category"})
    List<EquipmentListing> findByOwnerIdOrderByIdDesc(Long ownerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from EquipmentListing e where e.id = :id and e.owner.id = :ownerId")
    Optional<EquipmentListing> forOwnerUpdate(@Param("id") long id, @Param("ownerId") long ownerId);
}

interface Wishes extends JpaRepository<WishlistEntry,Long> {
    boolean existsByUserIdAndEquipmentId(Long userId, Long equipmentId);
    void deleteByUserIdAndEquipmentId(Long userId, Long equipmentId);
    @Query("select e from WishlistEntry w join w.equipment e join fetch e.owner join fetch e.category where w.user.id=:user order by w.id desc")
    List<EquipmentListing> saved(@Param("user") Long user);
}
