package com.ahmadda.infra.notification.mail.outbox;

import com.ahmadda.domain.notification.EmailDeliveryStatus;
import com.ahmadda.infra.notification.mail.EmailSender;
import com.ahmadda.support.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.SocketTimeoutException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
class EmailOutboxDispatcherTest extends IntegrationTest {

    @Autowired
    private EmailOutboxDispatcher dispatcher;

    @Autowired
    private EmailOutboxRepository repository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean(name = "gmailOnlyEmailSender")
    private EmailSender gmailSender;

    @AfterEach
    void cleanUp() {
        repository.deleteAllInBatch();
    }

    @Test
    void 실패_횟수와_30_60_120초_재시도_일정을_DB에_저장하고_4회째_실패는_DLQ로_보관한다() {
        EmailOutbox saved = save("one@example.invalid", true);
        doThrow(timeout()).when(emailSender).sendEmails(anyList(), anyString(), anyString());

        dispatcher.dispatchDue(LocalDateTime.now());
        EmailOutbox first = load(saved);
        assertThat(first.getStatus()).isEqualTo(EmailDeliveryStatus.FAILED);
        assertThat(first.getAttemptCount()).isEqualTo(1);
        assertThat(first.getNextAttemptAt()).isEqualTo(first.getFailedAt().plusSeconds(30));
        LocalDateTime next = first.getNextAttemptAt();

        assertThat(dispatcher.dispatchDue(next.minusSeconds(1))).isZero();
        dispatcher.dispatchDue(next);
        assertThat(load(saved).getNextAttemptAt()).isEqualTo(next.plusSeconds(60));
        next = load(saved).getNextAttemptAt();
        dispatcher.dispatchDue(next);
        assertThat(load(saved).getNextAttemptAt()).isEqualTo(next.plusSeconds(120));
        dispatcher.dispatchDue(load(saved).getNextAttemptAt());

        EmailOutbox exhausted = load(saved);
        assertThat(exhausted.getAttemptCount()).isEqualTo(4);
        assertThat(exhausted.getStatus()).isEqualTo(EmailDeliveryStatus.DEAD_LETTER);
        assertThat(exhausted.getFailureReason()).contains("SMTP timeout");
        assertThat(exhausted.getNextAttemptAt()).isNull();
        assertThat(dispatcher.dispatchDue(LocalDateTime.now().plusYears(1))).isZero();
        verify(emailSender, times(4)).sendEmails(anyList(), anyString(), anyString());
    }

    @Test
    void 새_워커도_DB의_재시도_일정을_읽어_복구된_수신자_전원을_발송한다() {
        String requestId = UUID.randomUUID().toString();
        List<EmailOutbox> saved = repository.saveAll(List.of(
                EmailOutbox.createNow(null, "one@example.invalid", "subject", "body", true, requestId),
                EmailOutbox.createNow(null, "two@example.invalid", "subject", "body", true, requestId),
                EmailOutbox.createNow(null, "three@example.invalid", "subject", "body", true, requestId)
        ));
        doThrow(timeout()).doNothing().when(emailSender).sendEmails(anyList(), anyString(), anyString());
        dispatcher.dispatchDue(LocalDateTime.now());
        LocalDateTime next = load(saved.getFirst()).getNextAttemptAt();

        var restarted = new EmailOutboxDispatcher(repository, gmailSender, emailSender);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> restarted.dispatchDue(next));

        for (EmailOutbox outbox : saved) {
            assertThat(load(outbox).getStatus()).isEqualTo(EmailDeliveryStatus.SENT);
            assertThat(load(outbox).getAttemptCount()).isEqualTo(2);
            assertThat(load(outbox).getNextAttemptAt()).isNull();
        }
        verify(emailSender, times(2)).sendEmails(
                List.of("one@example.invalid", "two@example.invalid", "three@example.invalid"), "subject", "body"
        );
    }

    @Test
    void 영구적인_인증실패는_재시도_예약없이_DLQ에_보관한다() {
        EmailOutbox saved = save("invalid@example.invalid", false);
        doThrow(new MailAuthenticationException("Invalid credentials"))
                .when(gmailSender).sendEmails(anyList(), anyString(), anyString());

        dispatcher.dispatchDue(LocalDateTime.now());

        assertThat(load(saved).getStatus()).isEqualTo(EmailDeliveryStatus.DEAD_LETTER);
        assertThat(load(saved).getAttemptCount()).isEqualTo(1);
        assertThat(load(saved).getNextAttemptAt()).isNull();
        verify(emailSender, never()).sendEmails(anyList(), anyString(), anyString());
    }

    @Test
    void 같은_수신자와_본문이어도_서로_다른_요청의_이력을_각각_갱신한다() {
        EmailOutbox first = save("same@example.invalid", true);
        EmailOutbox second = save("same@example.invalid", true);

        dispatcher.dispatchDue(LocalDateTime.now());

        assertThat(load(first).getStatus()).isEqualTo(EmailDeliveryStatus.SENT);
        assertThat(load(second).getStatus()).isEqualTo(EmailDeliveryStatus.PENDING);
        dispatcher.dispatchDue(LocalDateTime.now());
        assertThat(load(second).getStatus()).isEqualTo(EmailDeliveryStatus.SENT);
        verify(emailSender, times(2)).sendEmails(List.of("same@example.invalid"), "subject", "body");
    }

    @Test
    void 비즈니스_트랜잭션이_롤백되면_요청도_롤백되어_발송하지_않는다() {
        assertThrows(IllegalStateException.class, () ->
                new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    save("rolled-back@example.invalid", true);
                    throw new IllegalStateException("Business rollback");
                }));

        assertThat(dispatcher.dispatchDue(LocalDateTime.now())).isZero();
        assertThat(repository.count()).isZero();
        verify(emailSender, never()).sendEmails(anyList(), anyString(), anyString());
    }

    @Test
    void 발송_중_다른_워커는_잠긴_요청을_건너뛴다() throws Exception {
        EmailOutbox saved = save("concurrent@example.invalid", true);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test worker timed out");
            }
            return null;
        }).when(emailSender).sendEmails(anyList(), anyString(), anyString());
        var first = CompletableFuture.supplyAsync(() -> dispatcher.dispatchDue(LocalDateTime.now()));
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(dispatcher.dispatchDue(LocalDateTime.now())).isZero();
        } finally {
            release.countDown();
            first.get(10, TimeUnit.SECONDS);
        }

        assertThat(load(saved).getStatus()).isEqualTo(EmailDeliveryStatus.SENT);
        assertThat(load(saved).getAttemptCount()).isEqualTo(1);
        verify(emailSender, times(1)).sendEmails(anyList(), anyString(), anyString());
    }

    private EmailOutbox save(final String recipient, final boolean failoverEnabled) {
        return repository.save(EmailOutbox.createNow(null, recipient, "subject", "body", failoverEnabled));
    }

    @Test
    void 처리_중_워커가_중단되면_트랜잭션이_롤백되고_다음_워커가_다시_발송한다() {
        EmailOutbox saved = save("crash@example.invalid", true);
        doThrow(new AssertionError("Worker terminated")).doNothing()
                .when(emailSender).sendEmails(anyList(), anyString(), anyString());

        assertThrows(AssertionError.class, () -> dispatcher.dispatchDue(LocalDateTime.now()));
        assertThat(load(saved).getStatus()).isEqualTo(EmailDeliveryStatus.PENDING);
        assertThat(load(saved).getAttemptCount()).isZero();

        dispatcher.dispatchDue(LocalDateTime.now());

        assertThat(load(saved).getStatus()).isEqualTo(EmailDeliveryStatus.SENT);
        assertThat(load(saved).getAttemptCount()).isEqualTo(1);
        verify(emailSender, times(2)).sendEmails(anyList(), anyString(), anyString());
    }

    private EmailOutbox load(final EmailOutbox outbox) {
        return repository.findById(outbox.getId()).orElseThrow();
    }

    private MailSendException timeout() {
        return new MailSendException("SMTP timeout", new SocketTimeoutException("Read timed out"));
    }
}
