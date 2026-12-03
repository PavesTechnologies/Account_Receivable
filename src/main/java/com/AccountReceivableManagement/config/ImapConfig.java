package com.AccountReceivableManagement.config;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers {@code ar.mail.imap.*}. The beans themselves always load; polling checks the enabled flag. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ImapProperties.class)
public class ImapConfig {
}
