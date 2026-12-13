package com.hebao.claim;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PaymentBatchRepository extends JpaRepository<PaymentBatch, Long> {

    List<PaymentBatch> findAllByOrderByCreatedAtDesc();

    Page<PaymentBatch> findAllByOrderByCreatedAtDesc(Pageable pageable);
}
