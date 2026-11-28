package com.ahmadda.infra.notification.mail.outbox;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.Optional;

public interface EmailOutboxRepository extends JpaRepository<EmailOutbox, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<EmailOutbox> findTopByRecipientEmailAndSubjectAndBodyOrderByCreatedAtDesc(
            final String recipientEmail,
            final String subject,
            final String body
    );
}
