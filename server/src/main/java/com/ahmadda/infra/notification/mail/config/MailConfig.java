package com.ahmadda.infra.notification.mail.config;

import com.ahmadda.domain.notification.EmailNotifier;
import com.ahmadda.domain.notification.PushNotifier;
import com.ahmadda.domain.notification.Reminder;
import com.ahmadda.infra.notification.config.NotificationProperties;
import com.ahmadda.infra.notification.mail.AsyncEmailSender;
import com.ahmadda.infra.notification.mail.BccChunkingEmailSender;
import com.ahmadda.infra.notification.mail.EmailSender;
import com.ahmadda.infra.notification.mail.FailoverEmailSender;
import com.ahmadda.infra.notification.mail.GmailOnlyEmailSender;
import com.ahmadda.infra.notification.mail.NoopEmailSender;
import com.ahmadda.infra.notification.mail.OutboxEmailSender;
import com.ahmadda.infra.notification.mail.RetryableEmailSender;
import com.ahmadda.infra.notification.mail.SmtpEmailSender;
import com.ahmadda.infra.notification.mail.adapter.EmailNotifierAdapter;
import com.ahmadda.infra.notification.mail.outbox.EmailOutboxRepository;
import com.ahmadda.infra.notification.mail.outbox.EmailOutboxStatusHandler;
import io.github.resilience4j.retry.RetryRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.thymeleaf.TemplateEngine;

@Configuration
@EnableConfigurationProperties({NotificationProperties.class, SmtpProperties.class})
public class MailConfig {

    @Bean
    @Primary
    public Reminder reminder(
            @Qualifier("gmailOnlyEmailNotifier") final EmailNotifier emailNotifier,
            final PushNotifier pushNotifier
    ) {
        return new Reminder(emailNotifier, pushNotifier);
    }

    @Bean
    public Reminder failoverReminder(
            @Qualifier("failoverEmailNotifier") final EmailNotifier emailNotifier,
            final PushNotifier pushNotifier
    ) {
        return new Reminder(emailNotifier, pushNotifier);
    }

    @Bean
    public EmailNotifier gmailOnlyEmailNotifier(
            @Qualifier("gmailOnlyOutboxEmailSender") final EmailSender emailSender,
            final TemplateEngine templateEngine,
            final NotificationProperties notificationProperties
    ) {
        return new EmailNotifierAdapter(emailSender, templateEngine, notificationProperties);
    }

    @Bean
    public EmailNotifier failoverEmailNotifier(
            @Qualifier("outboxEmailSender") final EmailSender emailSender,
            final TemplateEngine templateEngine,
            final NotificationProperties notificationProperties
    ) {
        return new EmailNotifierAdapter(emailSender, templateEngine, notificationProperties);
    }

    @Bean
    public EmailSender outboxEmailSender(
            final EmailOutboxRepository emailOutboxRepository,
            @Qualifier("asyncFailoverEmailSender") final EmailSender failoverEmailSender
    ) {
        return new OutboxEmailSender(emailOutboxRepository, new BccChunkingEmailSender(failoverEmailSender, 50));
    }

    @Bean
    public EmailSender gmailOnlyOutboxEmailSender(
            final EmailOutboxRepository emailOutboxRepository,
            @Qualifier("asyncGmailOnlyEmailSender") final EmailSender gmailOnlyEmailSender
    ) {
        return new OutboxEmailSender(emailOutboxRepository, new BccChunkingEmailSender(gmailOnlyEmailSender, 100));
    }

    @Bean
    public EmailSender asyncFailoverEmailSender(
            @Qualifier("failoverEmailSender") final EmailSender failoverEmailSender,
            final RetryRegistry retryRegistry,
            final EmailOutboxStatusHandler emailOutboxStatusHandler
    ) {
        EmailSender retryable = new RetryableEmailSender(failoverEmailSender, retryRegistry, "failoverEmail", 4, 30000);
        return new AsyncEmailSender(retryable, emailOutboxStatusHandler);
    }

    @Bean
    public EmailSender asyncGmailOnlyEmailSender(
            @Qualifier("gmailOnlyEmailSender") final EmailSender gmailOnlyEmailSender,
            final RetryRegistry retryRegistry,
            final EmailOutboxStatusHandler emailOutboxStatusHandler
    ) {
        EmailSender retryable = new RetryableEmailSender(gmailOnlyEmailSender, retryRegistry, "googleEmail", 4, 30000);
        return new AsyncEmailSender(retryable, emailOutboxStatusHandler);
    }

    @Bean
    public EmailSender gmailOnlyEmailSender(
            @Qualifier("googleSmtpEmailSender") final EmailSender googleSmtpEmailSender
    ) {
        return new GmailOnlyEmailSender(googleSmtpEmailSender);
    }

    @Bean
    public EmailSender failoverEmailSender(
            @Qualifier("googleSmtpEmailSender") final EmailSender googleSmtpEmailSender,
            @Qualifier("awsSmtpEmailSender") final EmailSender awsSmtpEmailSender
    ) {
        return new FailoverEmailSender(googleSmtpEmailSender, awsSmtpEmailSender);
    }

    @Bean
    public EmailSender googleSmtpEmailSender(
            final SmtpProperties smtpProperties,
            final EmailOutboxStatusHandler emailOutboxStatusHandler
    ) {
        JavaMailSender sender = createJavaMailSender(smtpProperties.getGoogle());
        return new SmtpEmailSender(sender, emailOutboxStatusHandler);
    }

    @Bean
    public EmailSender awsSmtpEmailSender(
            final SmtpProperties smtpProperties,
            final EmailOutboxStatusHandler emailOutboxStatusHandler
    ) {
        JavaMailSender sender = createJavaMailSender(smtpProperties.getAws());
        return new SmtpEmailSender(sender, emailOutboxStatusHandler);
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "mail.noop", havingValue = "true")
    public EmailSender noopEmailSender() {
        return new NoopEmailSender();
    }

    private JavaMailSender createJavaMailSender(final SmtpProperties.Account acc) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(acc.getHost());
        sender.setPort(acc.getPort());
        sender.setUsername(acc.getUsername());
        sender.setPassword(acc.getPassword());
        sender.setDefaultEncoding("UTF-8");
        if (acc.getProperties() != null) {
            sender.getJavaMailProperties()
                    .putAll(acc.getProperties());
        }

        return sender;
    }
}
