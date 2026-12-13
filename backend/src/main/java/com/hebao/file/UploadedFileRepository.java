package com.hebao.file;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface UploadedFileRepository extends JpaRepository<UploadedFile, Long> {

    List<UploadedFile> findByIdInAndUploaderIdAndClaimIdIsNull(Collection<Long> ids, Long uploaderId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update UploadedFile file
            set file.claimId = :claimId
            where file.id = :id and file.uploaderId = :uploaderId and file.claimId is null
            """)
    int attach(Long id, Long uploaderId, Long claimId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update UploadedFile file
            set file.claimId = null
            where file.claimId = :claimId and file.id in :ids
            """)
    int detachFromClaim(Long claimId, Collection<Long> ids);

    List<UploadedFile> findByClaimIdIsNullAndCreatedAtBefore(Instant createdAt);

    @Query(value = """
            SELECT uf.*
            FROM uploaded_file uf
            WHERE uf.claim_id IS NULL
              AND uf.created_at < :cutoff
              AND NOT EXISTS (SELECT 1 FROM invoice_wallet iw WHERE iw.uploaded_file_id = uf.id)
              AND NOT EXISTS (SELECT 1 FROM invoice inv WHERE inv.file_object_key = uf.object_key)
            ORDER BY uf.id ASC
            LIMIT :limit
            """, nativeQuery = true)
    List<UploadedFile> findOrphanCandidates(Instant cutoff, int limit);
}
