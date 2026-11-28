package com.ahmadda.infra.notification.mail;

import com.ahmadda.infra.notification.mail.outbox.EmailOutboxStatusHandler;
import io.github.resilience4j.retry.RetryRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;

import java.net.SocketTimeoutException;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class AsyncEmailSenderTest {

    @Test
    void 최초_발송과_3회_재시도가_모두_실패하면_각_수신자를_최종실패로_보관한다() {
        EmailSender smtpSender = mock(EmailSender.class);
        var statusHandler = mock(EmailOutboxStatusHandler.class);
        var recipients = List.of("one@example.invalid", "two@example.invalid");
        var failure = new MailSendException("SMTP timeout", new SocketTimeoutException("Read timed out"));
        doThrow(failure).when(smtpSender).sendEmails(recipients, "subject", "body");
        var retryable = new RetryableEmailSender(smtpSender, RetryRegistry.ofDefaults(), "exhausted", 4, 10);
        var sender = new AsyncEmailSender(retryable, statusHandler);

        sender.sendEmails(recipients, "subject", "body");

        verify(smtpSender, times(4)).sendEmails(recipients, "subject", "body");
        for (String recipient : recipients) {
            verify(statusHandler).handleExhausted(recipient, "subject", "body", failure);
        }
    }

    @Test
    void 장애_회복_후_발송에_성공하면_최종실패로_보관하지_않는다() {
        EmailSender smtpSender = mock(EmailSender.class);
        var statusHandler = mock(EmailOutboxStatusHandler.class);
        var recipients = List.of("one@example.invalid");
        var failure = new MailSendException("SMTP timeout", new SocketTimeoutException("Read timed out"));
        doThrow(failure).doNothing().when(smtpSender).sendEmails(recipients, "subject", "body");
        var retryable = new RetryableEmailSender(smtpSender, RetryRegistry.ofDefaults(), "recovered", 4, 10);
        var sender = new AsyncEmailSender(retryable, statusHandler);

        sender.sendEmails(recipients, "subject", "body");

        verify(smtpSender, times(2)).sendEmails(recipients, "subject", "body");
        verify(statusHandler, never()).handleExhausted(anyString(), anyString(), anyString(), any());
    }
}
