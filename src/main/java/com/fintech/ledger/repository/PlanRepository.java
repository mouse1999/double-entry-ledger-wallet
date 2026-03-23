package com.fintech.ledger.repository;

import com.fintech.ledger.entity.PlanEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository for PlanEntity.
 *
 * Plans are INSERT-only once registered — there are no update methods
 * except deactivate() which sets active=false.
 */
public interface PlanRepository extends JpaRepository<PlanEntity, UUID> {

    Optional<PlanEntity> findByCode(String code);

    boolean existsByCode(String code);

    List<PlanEntity> findByActiveTrue();

    List<PlanEntity> findAllByOrderByPriceAmountAsc();
}
