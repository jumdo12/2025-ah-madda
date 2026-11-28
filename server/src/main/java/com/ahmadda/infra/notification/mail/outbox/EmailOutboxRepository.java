package com.ahmadda.infra.notification.mail.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.List;

public interface EmailOutboxRepository extends JpaRepository<EmailOutbox, Long> {

    @Query(value = """
            select * from email_outbox
            where status in ('PENDING', 'FAILED') and next_attempt_at <= :now
            order by next_attempt_at, email_outbox_id
            limit 1 for update skip locked
            """, nativeQuery = true)
    List<EmailOutbox> findNextDueForUpdate(LocalDateTime now);

    @Query(value = """
            select * from email_outbox
            where status in ('PENDING', 'FAILED') and next_attempt_at <= :now
              and request_id = :requestId
            order by next_attempt_at, email_outbox_id
            limit :batchSize for update skip locked
            """, nativeQuery = true)
    List<EmailOutbox> findBatchForUpdate(
            LocalDateTime now, String requestId, int batchSize
    );
}
