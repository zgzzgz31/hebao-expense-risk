package com.hebao.recognition;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface InvoiceRecognitionRepository extends MongoRepository<InvoiceRecognitionDocument, String> {

    List<InvoiceRecognitionDocument> findByClaimIdOrderByCreatedAtDesc(Long claimId);
}
