package com.AccountReceivableManagement.config.properties;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * {@code ar.mail.imap.*}: incoming client replies over Gmail IMAP. The username and password default to the
 * existing SMTP account ({@code spring.mail.username} / {@code spring.mail.password}, i.e. MAIL_USERNAME /
 * MAIL_PASSWORD) so the secret exists once. Off by default; when on but without credentials, polling is skipped and
 * reported as not configured - the application, SMTP and invoicing are never affected.
 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "ar.mail.imap")
public class ImapProperties {

    private boolean enabled = false;

    @NotBlank
    private String host = "imap.gmail.com";

    @Min(1)
    @Max(65535)
    private int port = 993;

    /** IMAP over SSL/TLS (imaps). Plain IMAP is not supported. */
    private boolean ssl = true;

    private String username;

    private String password;

    @NotBlank
    private String folder = "INBOX";

    /** Delay between polls. */
    private Duration pollInterval = Duration.ofSeconds(60);

    /** How far back the first sync (or a sync after a UIDVALIDITY change) looks. */
    @Min(0)
    @Max(365)
    private int initialLookbackDays = 14;

    /** Maximum new messages fetched per poll. */
    @Min(1)
    @Max(500)
    private int maxMessagesPerPoll = 50;

    /** Polling lease; must exceed the longest expected poll. */
    private Duration leaseDuration = Duration.ofMinutes(5);

    private Duration connectionTimeout = Duration.ofSeconds(10);

    private Duration readTimeout = Duration.ofSeconds(30);

    /** Processing attempts before a FAILED email waits for a manual retry. */
    @Min(1)
    @Max(20)
    private int maxProcessingAttempts = 5;

    private Duration retryBackoff = Duration.ofMinutes(2);

    @Min(1024)
    private long maxAttachmentBytes = 10L * 1024 * 1024;

    @Min(1)
    @Max(50)
    private int maxAttachmentsPerEmail = 10;

    /** Characters kept of each body (text and HTML); longer bodies are truncated and flagged. */
    @Min(1000)
    private int maxBodyChars = 200_000;

    private Resolution resolution = new Resolution();

    @Getter
    @Setter
    public static class Resolution {
        /**
         * Whether a resolution response needs Finance Manager approval (maker-checker) before it can be sent. On by
         * default, as for every other client-facing financial action; switching it off is a Finance decision.
         */
        private boolean approvalRequired = true;
    }

    /** Credentials present (they are never logged or returned). */
    public boolean isConfigured() {
        return username != null && !username.isBlank() && password != null && !password.isBlank();
    }

    public String mailboxIdentity() {
        return username == null ? "" : username.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
