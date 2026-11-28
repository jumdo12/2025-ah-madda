package com.ahmadda.infra.notification.mail.outbox;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "mail.noop", havingValue = "false", matchIfMissing = true)
public class EmailOutboxWorker {

    private final EmailOutboxDispatcher dispatcher;

    @Scheduled(fixedDelayString = "${mail.outbox.poll-delay-ms:1000}", scheduler = "emailOutboxScheduler")
    public void dispatch() {
        try {
            dispatcher.dispatchDue(LocalDateTime.now());
        } catch (RuntimeException failure) {
            log.error("mailOutboxDispatchFailed", failure);
        }
    }
}
