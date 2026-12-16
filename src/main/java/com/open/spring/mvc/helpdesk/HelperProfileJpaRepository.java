package com.open.spring.mvc.helpdesk;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface HelperProfileJpaRepository extends JpaRepository<HelperProfileEntity, String> {

    List<HelperProfileEntity> findByAvailableTrueOrderByHelpedCountDescNameAsc();
}
