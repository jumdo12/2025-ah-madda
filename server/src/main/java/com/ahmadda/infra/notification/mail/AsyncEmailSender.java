package com.ahmadda.infra.notification.mail;

import com.ahmadda.infra.notification.mail.outbox.EmailOutboxStatusHandler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;

import java.util.List;

@Slf4j
@RequiredArgsConstructor
public class AsyncEmailSender implements EmailSender {

    private final EmailSender delegate;
    private final EmailOutboxStatusHandler emailOutboxStatusHandler;

    @Override
    @Async
    public void sendEmails(final List<String> recipientEmails, final String subject, final String body) {
        try {
            delegate.sendEmails(recipientEmails, subject, body);
        } catch (RuntimeException cause) {
            for (String recipientEmail : recipientEmails) {
                try {
                    emailOutboxStatusHandler.handleExhausted(recipientEmail, subject, body, cause);
                } catch (RuntimeException recordingFailure) {
                    log.error("mailDeadLetterRecordingFailed - subject: {}", subject, recordingFailure);
                }
            }
            log.error("mailDeliveryExhausted - subject: {}, recipients: {}", subject, recipientEmails.size(), cause);
        }
    }
}
