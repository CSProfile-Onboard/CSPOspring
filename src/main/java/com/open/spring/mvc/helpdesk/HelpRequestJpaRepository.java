package com.open.spring.mvc.helpdesk;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface HelpRequestJpaRepository extends JpaRepository<HelpRequestEntity, String> {

    List<HelpRequestEntity> findTop200ByStatusOrderByCreatedAtDesc(String status);

    List<HelpRequestEntity> findTop200ByOrderByCreatedAtDesc();

    List<HelpRequestEntity> findTop100ByRequesterUidOrderByCreatedAtDesc(String requesterUid);

    List<HelpRequestEntity> findTop100ByHelperUidOrderByCreatedAtDesc(String helperUid);

    long countByRequesterUidAndStatus(String requesterUid, String status);
}
