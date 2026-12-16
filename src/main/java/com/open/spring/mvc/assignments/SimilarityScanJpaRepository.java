package com.open.spring.mvc.assignments;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SimilarityScanJpaRepository extends JpaRepository<SimilarityScanEntity, Long> {
    Optional<SimilarityScanEntity> findFirstByAssignmentIdOrderByIdDesc(Long assignmentId);

    Optional<SimilarityScanEntity> findFirstByAssignmentIdAndStatusOrderByIdDesc(Long assignmentId,
            SimilarityScanEntity.Status status);

    List<SimilarityScanEntity> findByStatus(SimilarityScanEntity.Status status);
}
