package com.open.spring.mvc.assignments;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SimilarityFlagJpaRepository extends JpaRepository<SimilarityFlagEntity, Long> {
    List<SimilarityFlagEntity> findByScanIdOrderByScoreDescIdAsc(Long scanId);
}
