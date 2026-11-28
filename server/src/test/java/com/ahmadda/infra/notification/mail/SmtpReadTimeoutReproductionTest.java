package com.ahmadda.infra.notification.mail;

import com.ahmadda.infra.notification.mail.outbox.EmailOutboxStatusHandler;
import io.github.resilience4j.retry.RetryRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class SmtpReadTimeoutReproductionTest {

    private static final List<String> RECIPIENTS = List.of("recipient@example.invalid");
    private static final String SUBJECT = "SMTP timeout reproduction";
    private static final String BODY = "Local SMTP test";
    private static final int READ_TIMEOUT_MILLIS = 1000;

    @Test
    void 최종_접수_응답이_제한시간_안에_도착하면_발송에_성공한다() throws Exception {
        try (var server = new DelayedSmtpServer(0)) {
            SmtpEmailSender sender = createSender(server);

            sender.sendEmails(RECIPIENTS, SUBJECT, BODY);

            assertThat(server.acceptedMessages.get()).isEqualTo(1);
        }
    }

    @Test
    void 본문을_접수해도_최종_응답이_늦으면_읽기_타임아웃이_발생한다() throws Exception {
        try (var server = new DelayedSmtpServer(2000)) {
            SmtpEmailSender sender = createSender(server);

            MailSendException failure = assertThrows(
                    MailSendException.class,
                    () -> sender.sendEmails(RECIPIENTS, SUBJECT, BODY)
            );

            assertReadTimeout(failure);
            assertThat(server.acceptedMessages.get()).isEqualTo(1);
        }
    }

    @Test
    void 메시지별_실패에_들어간_타임아웃도_최대_횟수까지_재시도한다() throws Exception {
        try (var server = new DelayedSmtpServer(1500)) {
            SmtpEmailSender smtpSender = spy(createSender(server));
            EmailSender retryable = new RetryableEmailSender(
                    smtpSender, RetryRegistry.ofDefaults(), "smtpReproduction", 2, 10
            );

            MailSendException failure = assertThrows(
                    MailSendException.class,
                    () -> retryable.sendEmails(RECIPIENTS, SUBJECT, BODY)
            );

            assertReadTimeout(failure);
            verify(smtpSender, times(2)).sendEmails(RECIPIENTS, SUBJECT, BODY);
            assertThat(server.acceptedMessages.get()).isEqualTo(2);
        }
    }

    @Test
    void 일시적인_SMTP_장애가_회복되면_백오프_재시도로_전체_수신자에게_발송한다() throws Exception {
        try (var server = new DelayedSmtpServer(0, 2)) {
            var recipients = List.of("one@example.invalid", "two@example.invalid", "three@example.invalid");
            var statusHandler = mock(EmailOutboxStatusHandler.class);
            SmtpEmailSender smtpSender = spy(createSender(server, statusHandler));
            var registry = RetryRegistry.ofDefaults();
            EmailSender retryable = new RetryableEmailSender(smtpSender, registry, "smtpRecovery", 4, 30);
            var waits = new java.util.ArrayList<Long>();
            registry.retry("smtpRecovery").getEventPublisher()
                    .onRetry(event -> waits.add(event.getWaitInterval().toMillis()));

            retryable.sendEmails(recipients, SUBJECT, BODY);

            assertThat(waits).containsExactly(30L, 60L);
            assertThat(server.acceptedMessages.get()).isEqualTo(1);
            verify(smtpSender, times(3)).sendEmails(recipients, SUBJECT, BODY);
            for (String recipient : recipients) {
                verify(statusHandler).handleSuccess(recipient, SUBJECT, BODY);
            }
        }
    }

    private SmtpEmailSender createSender(final DelayedSmtpServer server) {
        return createSender(server, mock(EmailOutboxStatusHandler.class));
    }

    @Test
    @Timeout(45)
    void 고정간격은_소진하고_30초_백오프는_20초_SMTP_장애에서_복구된다() throws Exception {
        try (var server = new DelayedSmtpServer(0, 0, 20000)) {
            SmtpEmailSender smtpSender = spy(createSender(server));
            Retry fixedRetry = Retry.of("fixedRetry", RetryConfig.custom()
                    .maxAttempts(4)
                    .waitDuration(Duration.ofSeconds(1))
                    .build());
            assertThrows(MailSendException.class, () -> Retry.decorateRunnable(
                    fixedRetry, () -> smtpSender.sendEmails(RECIPIENTS, SUBJECT, BODY)
            ).run());
            assertThat(server.acceptedMessages.get()).isZero();
            EmailSender retryable = new RetryableEmailSender(
                    smtpSender, RetryRegistry.ofDefaults(), "smtpRealBackoff", 4, 30000
            );
            long start = System.nanoTime();

            retryable.sendEmails(RECIPIENTS, SUBJECT, BODY);

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofSeconds(30));
            assertThat(server.acceptedMessages.get()).isEqualTo(1);
            verify(smtpSender, times(6)).sendEmails(RECIPIENTS, SUBJECT, BODY);
        }
    }

    private SmtpEmailSender createSender(
            final DelayedSmtpServer server,
            final EmailOutboxStatusHandler statusHandler
    ) {
        var javaMailSender = new JavaMailSenderImpl();
        javaMailSender.setHost(InetAddress.getLoopbackAddress().getHostAddress());
        javaMailSender.setPort(server.serverSocket.getLocalPort());
        javaMailSender.getJavaMailProperties().setProperty("mail.smtp.connectiontimeout", "1000");
        javaMailSender.getJavaMailProperties().setProperty("mail.smtp.timeout", String.valueOf(READ_TIMEOUT_MILLIS));
        javaMailSender.getJavaMailProperties().setProperty("mail.smtp.quitwait", "false");

        return new SmtpEmailSender(javaMailSender, statusHandler);
    }

    private void assertReadTimeout(final MailSendException failure) {
        assertThat(failure).isNotNull();
        assertThat(failure.getCause()).isNull();
        assertThat(failure.getMessageExceptions()).hasSize(1);
        assertThat(failure.getMessageExceptions()[0])
                .hasMessageContaining("Exception reading response")
                .hasRootCauseInstanceOf(SocketTimeoutException.class);
    }

    private static class DelayedSmtpServer implements AutoCloseable {

        private final ServerSocket serverSocket;
        private final long acknowledgementDelayMillis;
        private final AtomicInteger remainingFailures;
        private final long availableAtNanos;
        private final AtomicInteger acceptedMessages = new AtomicInteger();
        private final Thread worker;
        private volatile Socket clientSocket;
        private volatile Throwable serverFailure;

        private DelayedSmtpServer(final long acknowledgementDelayMillis) throws Exception {
            this(acknowledgementDelayMillis, 0);
        }

        private DelayedSmtpServer(final long acknowledgementDelayMillis, final int initialFailures) throws Exception {
            this(acknowledgementDelayMillis, initialFailures, 0);
        }

        private DelayedSmtpServer(
                final long acknowledgementDelayMillis,
                final int initialFailures,
                final long outageMillis
        ) throws Exception {
            this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            this.acknowledgementDelayMillis = acknowledgementDelayMillis;
            this.remainingFailures = new AtomicInteger(initialFailures);
            this.availableAtNanos = System.nanoTime() + Duration.ofMillis(outageMillis).toNanos();
            this.worker = new Thread(this::serve, "smtp-timeout-reproduction");
            this.worker.start();
        }

        private void serve() {
            while (!serverSocket.isClosed()) {
                serveConnection();
            }
        }

        private void serveConnection() {
            try (Socket socket = serverSocket.accept()) {
                clientSocket = socket;
                socket.setSoTimeout(5000);
                var reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)
                );
                var writer = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.US_ASCII);
                reply(writer, "220 localhost");
                String command;
                while ((command = reader.readLine()) != null) {
                    if (command.equals("DATA")) {
                        reply(writer, "354 send body");
                        readBody(reader);
                        acceptedMessages.incrementAndGet();
                        Thread.sleep(acknowledgementDelayMillis);
                        reply(writer, "250 accepted");
                    } else if (command.startsWith("MAIL FROM:")
                            && (remainingFailures.getAndUpdate(n -> Math.max(0, n - 1)) > 0
                            || System.nanoTime() < availableAtNanos)) {
                        reply(writer, "451 temporary SMTP outage");
                    } else if (command.equals("QUIT")) {
                        reply(writer, "221 bye");
                        return;
                    } else {
                        reply(writer, "250 OK");
                    }
                }
            } catch (SocketException ex) {
                // A read timeout makes the client abort the connection before the delayed acknowledgement.
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (Exception ex) {
                if (!serverSocket.isClosed()) {
                    serverFailure = ex;
                }
            }
        }

        private void readBody(final BufferedReader reader) throws Exception {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.equals(".")) {
                    return;
                }
            }
            throw new IllegalStateException("SMTP connection closed before the end of DATA");
        }

        private void reply(final PrintWriter writer, final String response) {
            writer.print(response + "\r\n");
            writer.flush();
        }

        @Override
        public void close() throws Exception {
            serverSocket.close();
            if (clientSocket != null) {
                clientSocket.close();
            }
            worker.interrupt();
            worker.join(3000);
            assertThat(worker.isAlive()).isFalse();
            assertThat(serverFailure).isNull();
        }
    }
}
