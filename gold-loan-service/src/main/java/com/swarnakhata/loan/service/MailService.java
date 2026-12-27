package com.swarnakhata.loan.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Service;

import java.util.Properties;

/**
 * Sends plain-text email through the SMTP server named in the MAIL_* settings.
 * When MAIL_HOST is empty nothing is sent (see {@link #isConfigured()}).
 */
@Service
public class MailService {

    private static final Logger log = LoggerFactory.getLogger(MailService.class);

    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String from;
    private volatile JavaMailSenderImpl sender;

    public MailService(@Value("${app.mail.host:}") String host,
                       @Value("${app.mail.port:587}") int port,
                       @Value("${app.mail.username:}") String username,
                       @Value("${app.mail.password:}") String password,
                       @Value("${app.mail.from:}") String from) {
        this.host = host == null ? "" : host.trim();
        this.port = port;
        this.username = username == null ? "" : username.trim();
        this.password = password == null ? "" : password;
        this.from = (from == null || from.isBlank()) ? this.username : from.trim();
    }

    public boolean isConfigured() {
        return !host.isBlank() && !from.isBlank();
    }

    /** Throws a RuntimeException when the server refuses the message. Callers decide whether that matters. */
    public void send(String to, String subject, String body) {
        if (!isConfigured()) {
            throw new IllegalStateException("Email is not set up (MAIL_HOST / MAIL_FROM are empty).");
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(subject);
        message.setText(body);
        sender().send(message);
        log.info("Email sent to {} ({})", to, subject);
    }

    /** An e-mail with a plain-text part and an HTML part (tables). Throws a RuntimeException when the server refuses it. */
    public void sendRich(String to, String subject, String plainText, String html) {
        if (!isConfigured()) {
            throw new IllegalStateException("Email is not set up (MAIL_HOST / MAIL_FROM are empty).");
        }
        try {
            jakarta.mail.internet.MimeMessage message = sender().createMimeMessage();
            org.springframework.mail.javamail.MimeMessageHelper helper =
                    new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(plainText, html);
            sender().send(message);
        } catch (jakarta.mail.MessagingException e) {
            throw new IllegalStateException("Could not build the e-mail: " + e.getMessage(), e);
        }
        log.info("Email sent to {} ({})", to, subject);
    }

    private JavaMailSenderImpl sender() {
        JavaMailSenderImpl s = sender;
        if (s == null) {
            synchronized (this) {
                if (sender == null) {
                    JavaMailSenderImpl created = new JavaMailSenderImpl();
                    created.setHost(host);
                    created.setPort(port);
                    if (!username.isBlank()) {
                        created.setUsername(username);
                        created.setPassword(password);
                    }
                    Properties props = created.getJavaMailProperties();
                    props.put("mail.smtp.auth", String.valueOf(!username.isBlank()));
                    if (port == 465) {
                        props.put("mail.smtp.ssl.enable", "true");
                    } else {
                        props.put("mail.smtp.starttls.enable", "true");
                    }
                    props.put("mail.smtp.connectiontimeout", "10000");
                    props.put("mail.smtp.timeout", "15000");
                    props.put("mail.smtp.writetimeout", "15000");
                    sender = created;
                }
                s = sender;
            }
        }
        return s;
    }
}
