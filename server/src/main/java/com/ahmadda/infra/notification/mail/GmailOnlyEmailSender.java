package com.ahmadda.infra.notification.mail;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.RequiredArgsConstructor;

import java.util.List;

@RequiredArgsConstructor
public class GmailOnlyEmailSender implements EmailSender {

    private final EmailSender gmailEmailSender;

    @Override
    @CircuitBreaker(name = "primaryEmail")
    public void sendEmails(final List<String> recipientEmails, final String subject, final String body) {
        gmailEmailSender.sendEmails(recipientEmails, subject, body);
    }
}
