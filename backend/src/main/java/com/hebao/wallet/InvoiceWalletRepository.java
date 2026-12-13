package com.hebao.wallet;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface InvoiceWalletRepository extends JpaRepository<InvoiceWalletItem, Long> {

    List<InvoiceWalletItem> findByUserIdOrderByCreatedAtDesc(Long userId);

    List<InvoiceWalletItem> findByUserIdAndStatusOrderByCreatedAtDesc(Long userId, String status);

    List<InvoiceWalletItem> findByUploadedFileIdIn(Collection<Long> uploadedFileIds);

    List<InvoiceWalletItem> findByClaimId(Long claimId);

    boolean existsByUploadedFileId(Long uploadedFileId);

    boolean existsByUserIdAndFileSha256AndStatus(Long userId, String fileSha256, String status);
}
