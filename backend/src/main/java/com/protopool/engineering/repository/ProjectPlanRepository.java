package com.protopool.engineering.repository;

import com.protopool.engineering.model.ProjectPlan;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ProjectPlanRepository extends JpaRepository<ProjectPlan, Long> {

    @EntityGraph(attributePaths = "items")
    List<ProjectPlan> findByStudentIdOrderByUpdatedAtDesc(Long studentId);

    @EntityGraph(attributePaths = "items")
    Optional<ProjectPlan> findWithItemsByIdAndStudentId(Long id, Long studentId);
}
