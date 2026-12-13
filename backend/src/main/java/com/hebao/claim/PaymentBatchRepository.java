package com.hebao.claim;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PaymentBatchRepository extends JpaRepository<PaymentBatch, Long> {

    List<PaymentBatch> findAllByOrderByCreatedAtDesc();
}
