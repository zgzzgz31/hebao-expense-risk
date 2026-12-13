package com.hebao.outbox;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    @Query("""
            select e from OutboxEvent e
            where (e.status = 'PENDING' or e.status = 'SENDING')
              and e.nextRetryAt <= :deadline
            order by e.id asc
            """)
    List<OutboxEvent> findRelayCandidates(Instant deadline, Pageable pageable);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update OutboxEvent e
            set e.status = 'SENDING', e.nextRetryAt = :leaseUntil
            where e.id = :id
              and (e.status = 'PENDING' or (e.status = 'SENDING' and e.nextRetryAt <= :now))
            """)
    int claimForSending(Long id, Instant now, Instant leaseUntil);

    List<OutboxEvent> findTop50ByOrderByIdDesc();

    long countByStatus(String status);

    long countByStatusIn(Collection<String> statuses);

    @Modifying
    @Transactional
    @Query(value = "DELETE FROM outbox_event WHERE status = 'SENT' AND sent_at IS NOT NULL AND sent_at < :cutoff LIMIT :limit", nativeQuery = true)
    int deleteSentBefore(Instant cutoff, int limit);
}
