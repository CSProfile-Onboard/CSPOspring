package com.open.spring.mvc.loginactivity;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface LoginEventJpaRepository extends JpaRepository<LoginEventEntity, Long> {

    List<LoginEventEntity> findTop20ByUidOrderByHappenedAtDesc(String uid);

    long countByUidAndSeenFalse(String uid);

    @Modifying
    @Transactional
    @Query("UPDATE LoginEvent e SET e.seen = true WHERE e.uid = :uid AND e.seen = false")
    int markSeen(@Param("uid") String uid);

    @Modifying
    @Transactional
    long deleteByUidAndHappenedAtBefore(String uid, Instant before);
}
