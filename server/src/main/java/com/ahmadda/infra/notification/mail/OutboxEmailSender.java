package com.ahmadda.infra.notification.mail;

import com.ahmadda.infra.notification.mail.outbox.EmailOutbox;
import com.ahmadda.infra.notification.mail.outbox.EmailOutboxRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@RequiredArgsConstructor
public class OutboxEmailSender implements EmailSender {

    private final EmailOutboxRepository emailOutboxRepository;
    private final boolean failoverEnabled;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void sendEmails(final List<String> recipientEmails, final String subject, final String body) {
        saveOutboxes(null, recipientEmails, subject, body);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void sendEventEmails(
            final Long eventId,
            final List<String> recipientEmails,
            final String subject,
            final String body
    ) {
        saveOutboxes(eventId, recipientEmails, subject, body);
    }

    private void saveOutboxes(
            final Long eventId,
            final List<String> recipientEmails,
            final String subject,
            final String body
    ) {
        String requestId = UUID.randomUUID().toString();
        List<EmailOutbox> outboxes = recipientEmails.stream()
                .map(recipientEmail -> EmailOutbox.createNow(
                        eventId, recipientEmail, subject, body, failoverEnabled, requestId
                ))
                .toList();
        emailOutboxRepository.saveAll(outboxes);
    }
}
