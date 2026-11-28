package com.ahmadda.infra.notification.mail.outbox;

import com.ahmadda.infra.notification.mail.EmailSender;
import com.ahmadda.infra.notification.mail.RetryableEmailSender;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Slf4j
@Service
public class EmailOutboxDispatcher {

    private static final int MAX_ATTEMPTS = 4;
    private static final long INITIAL_RETRY_DELAY_SECONDS = 30;

    private final EmailOutboxRepository repository;
    private final EmailSender gmailSender;
    private final EmailSender failoverSender;

    public EmailOutboxDispatcher(
            final EmailOutboxRepository repository,
            @Qualifier("gmailOnlyEmailSender") final EmailSender gmailSender,
            @Qualifier("failoverEmailSender") final EmailSender failoverSender
    ) {
        this.repository = repository;
        this.gmailSender = gmailSender;
        this.failoverSender = failoverSender;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public int dispatchDue(final LocalDateTime now) {
        List<EmailOutbox> candidates = repository.findNextDueForUpdate(now);
        if (candidates.isEmpty()) {
            return 0;
        }
        EmailOutbox first = candidates.getFirst();
        List<EmailOutbox> batch = repository.findBatchForUpdate(
                now, first.getRequestId(), first.isFailoverEnabled() ? 50 : 100
        );
        batch.forEach(EmailOutbox::recordAttempt);
        EmailSender sender = first.isFailoverEnabled() ? failoverSender : gmailSender;
        try {
            sender.sendEmails(batch.stream().map(EmailOutbox::getRecipientEmail).toList(),
                    first.getSubject(), first.getBody());
            batch.forEach(outbox -> outbox.markSent(LocalDateTime.now()));
        } catch (RuntimeException failure) {
            boolean retryable = RetryableEmailSender.isRetryable(failure);
            LocalDateTime failedAt = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
            LocalDateTime scanTime = now.truncatedTo(ChronoUnit.MICROS);
            LocalDateTime scheduleFrom = failedAt.isBefore(scanTime) ? scanTime : failedAt;
            for (EmailOutbox outbox : batch) {
                if (!retryable || outbox.getAttemptCount() >= MAX_ATTEMPTS) {
                    outbox.markDeadLetter(failedAt, failure.toString());
                } else {
                    outbox.markFailed(failedAt, failure.toString());
                    long delaySeconds = (long) (INITIAL_RETRY_DELAY_SECONDS
                            * Math.pow(2, outbox.getAttemptCount() - 1));
                    outbox.scheduleRetry(scheduleFrom.plusSeconds(delaySeconds));
                }
            }
            log.warn("mailOutboxAttemptFailed - count: {}, retryable: {}", batch.size(), retryable, failure);
        }
        return batch.size();
    }
}
