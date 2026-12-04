package com.protopool.engineering.repository;

import com.protopool.engineering.model.EquipmentCoaSpec;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface EquipmentCoaSpecRepository extends JpaRepository<EquipmentCoaSpec, Long> {
    List<EquipmentCoaSpec> findByEquipmentIdIn(Collection<Long> equipmentIds);
}
