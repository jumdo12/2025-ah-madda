package com.ahmadda.infra.notification.mail.outbox;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@SpringJUnitConfig(EmailOutboxWorkerTest.Config.class)
@TestPropertySource(properties = {"mail.noop=false", "mail.outbox.poll-delay-ms=25"})
@DirtiesContext
class EmailOutboxWorkerTest {

    @Autowired
    private EmailOutboxDispatcher dispatcher;

    @Test
    void 전용_스케줄러가_주기적으로_DB_발송_워커를_실행한다() throws Exception {
        var threads = new LinkedBlockingQueue<String>();
        doAnswer(invocation -> {
            threads.add(Thread.currentThread().getName());
            return 0;
        }).when(dispatcher).dispatchDue(any());

        assertThat(threads.poll(5, TimeUnit.SECONDS)).startsWith("email-outbox-");
    }

    @Configuration
    @EnableScheduling
    static class Config {

        @Bean
        EmailOutboxDispatcher dispatcher() {
            return mock(EmailOutboxDispatcher.class);
        }

        @Bean
        EmailOutboxWorker worker(EmailOutboxDispatcher dispatcher) {
            return new EmailOutboxWorker(dispatcher);
        }

        @Bean
        ThreadPoolTaskScheduler taskScheduler() {
            var scheduler = new ThreadPoolTaskScheduler();
            scheduler.setThreadNamePrefix("global-");
            return scheduler;
        }

        @Bean
        ThreadPoolTaskScheduler emailOutboxScheduler() {
            var scheduler = new ThreadPoolTaskScheduler();
            scheduler.setThreadNamePrefix("email-outbox-");
            return scheduler;
        }
    }
}
