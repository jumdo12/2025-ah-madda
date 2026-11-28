package com.ahmadda.infra.notification.mail;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import jakarta.mail.MessagingException;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.springframework.mail.MailSendException;

import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

@Slf4j
public class RetryableEmailSender implements EmailSender {

    private final EmailSender delegate;
    private final Retry retry;

    public RetryableEmailSender(
            final EmailSender delegate,
            final RetryRegistry retryRegistry,
            final String retryName,
            final int maxAttempts,
            final long waitMillis
    ) {
        this.delegate = delegate;
        this.retry = retryRegistry.retry(
                retryName,
                RetryConfig.custom()
                        .maxAttempts(maxAttempts)
                        .intervalFunction(IntervalFunction.ofExponentialBackoff(waitMillis, 2.0))
                        .retryOnException(RetryableEmailSender::isRetryable)
                        .failAfterMaxAttempts(true)
                        .build()
        );
        this.retry.getEventPublisher().onRetry(event -> log.warn(
                "mailRetryScheduled - name: {}, retry: {}, waitMillis: {}",
                event.getName(), event.getNumberOfRetryAttempts(), event.getWaitInterval().toMillis()
        ));
    }

    @Override
    public void sendEmails(final List<String> recipientEmails, final String subject, final String body) {
        Runnable runnable = Retry.decorateRunnable(
                retry,
                () -> delegate.sendEmails(recipientEmails, subject, body)
        );

        try {
            runnable.run();
        } catch (Exception ex) {
            log.error(
                    "mailRetryError - name: {}, recipientEmails: {}, cause: {}",
                    retry.getName(),
                    recipientEmails,
                    ex.getMessage(),
                    ex
            );
            throw ex;
        }
    }

    public static boolean isRetryable(final Throwable ex) {
        var exceptions = new ArrayDeque<Throwable>();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        exceptions.add(ex);
        while (!exceptions.isEmpty()) {
            Throwable current = exceptions.removeFirst();
            if (!visited.add(current)) {
                continue;
            }
            if (current instanceof SocketTimeoutException
                    || current instanceof SocketException
                    || current instanceof CallNotPermittedException) {
                return true;
            }
            if (current instanceof SMTPSendFailedException smtpFailure
                    && smtpFailure.getReturnCode() / 100 == 4) {
                return true;
            }
            if (current instanceof SMTPAddressFailedException addressFailure
                    && addressFailure.getReturnCode() / 100 == 4) {
                return true;
            }
            if (current instanceof MailSendException mailFailure) {
                exceptions.addAll(mailFailure.getFailedMessages().values());
            }
            if (current instanceof MessagingException messagingFailure && messagingFailure.getNextException() != null) {
                exceptions.add(messagingFailure.getNextException());
            }
            if (current.getCause() != null) {
                exceptions.add(current.getCause());
            }
        }
        return false;
    }
}
