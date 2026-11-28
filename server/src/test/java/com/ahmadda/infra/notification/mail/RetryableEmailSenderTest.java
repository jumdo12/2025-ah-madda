package com.ahmadda.infra.notification.mail;

import io.github.resilience4j.retry.RetryRegistry;
import jakarta.mail.MessagingException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class RetryableEmailSenderTest {

    private RetryableEmailSender sut;
    private EmailSender delegate;
    private List<String> recipients;
    private String subject;
    private String body;

    @BeforeEach
    void setUp() {
        delegate = mock(EmailSender.class);
        var retryRegistry = RetryRegistry.ofDefaults();
        sut = new RetryableEmailSender(delegate, retryRegistry, "testRetry", 3, 10);

        recipients = List.of("user@example.com");
        subject = "테스트 이메일";
        body = "본문 내용입니다.";
    }

    @Test
    void 첫번째_시도에_성공하면_재시도하지_않는다() {
        // when
        sut.sendEmails(recipients, subject, body);

        // then
        verify(delegate, times(1)).sendEmails(recipients, subject, body);
    }

    @Test
    void 첫번째_시도에_실패해도_재시도한다() {
        // given
        var cause = new SocketTimeoutException("timeout");
        var ex = new MailSendException("mail send failed", cause);

        doThrow(ex)
                .doNothing()
                .when(delegate)
                .sendEmails(recipients, subject, body);

        // when
        sut.sendEmails(recipients, subject, body);

        // then
        verify(delegate, times(2)).sendEmails(recipients, subject, body);
    }

    @Test
    void 최대_시도횟수까지_실패하면_예외가_발생한다() {
        // given
        var cause = new SocketTimeoutException("timeout");
        var ex = new MailSendException("mail send failed", cause);

        doThrow(ex)
                .when(delegate)
                .sendEmails(recipients, subject, body);

        // when & then
        assertThatThrownBy(() -> sut.sendEmails(recipients, subject, body))
                .isInstanceOf(MailSendException.class);

        verify(delegate, times(3)).sendEmails(recipients, subject, body);
    }

    @Test
    void 재시도_대기시간은_30초부터_두배씩_증가하고_최초시도_포함_4회로_제한된다() {
        var registry = RetryRegistry.ofDefaults();
        new RetryableEmailSender(delegate, registry, "productionPolicy", 4, 30000);
        var config = registry.retry("productionPolicy").getRetryConfig();

        assertThat(config.getMaxAttempts()).isEqualTo(4);
        assertThat(config.getIntervalFunction().apply(1)).isEqualTo(30000);
        assertThat(config.getIntervalFunction().apply(2)).isEqualTo(60000);
        assertThat(config.getIntervalFunction().apply(3)).isEqualTo(120000);
    }

    @Test
    void 메시지별_실패_목록에_포함된_읽기_타임아웃도_재시도한다() {
        var failure = new MailSendException(Map.of(
                "message", new MessagingException("Exception reading response", new SocketTimeoutException("timeout"))
        ));
        doThrow(failure).doNothing().when(delegate).sendEmails(recipients, subject, body);

        sut.sendEmails(recipients, subject, body);

        verify(delegate, times(2)).sendEmails(recipients, subject, body);
    }

    @Test
    void 영구적인_인증실패는_재시도하지_않는다() {
        doThrow(new org.springframework.mail.MailAuthenticationException("Invalid credentials"))
                .when(delegate).sendEmails(recipients, subject, body);

        assertThatThrownBy(() -> sut.sendEmails(recipients, subject, body))
                .isInstanceOf(org.springframework.mail.MailAuthenticationException.class);
        verify(delegate, times(1)).sendEmails(recipients, subject, body);
    }
}
