package com.swarnakhata.loan.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

/**
 * Signed session tokens. Both services read the same random secret from the database,
 * so a session created by the KYC service is also accepted by the loan service.
 */
@Component
public class SessionTokens {

    public static final String COOKIE = "SK_SESSION";
    public static final long LIFETIME_SECONDS = 30 * 60; // session ends 30 minutes after login

    public record Session(String username, String role) {}

    private final JdbcTemplate jdbc;
    private volatile byte[] secret;

    public SessionTokens(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String create(String username, String role) {
        String data = encode((username + "\n" + role + "\n" + (Instant.now().getEpochSecond() + LIFETIME_SECONDS))
                .getBytes(StandardCharsets.UTF_8));
        return data + "." + sign(data);
    }

    /** Returns the session, or null if the token is missing, altered or expired. */
    public Session verify(String token) {
        if (token == null) return null;
        String[] parts = token.split("\\.");
        if (parts.length != 2 || !MessageDigest.isEqual(
                sign(parts[0]).getBytes(StandardCharsets.UTF_8), parts[1].getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        String[] fields = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8).split("\n");
        if (fields.length != 3 || Long.parseLong(fields[2]) < Instant.now().getEpochSecond()) return null;
        return new Session(fields[0], fields[1]);
    }

    private String sign(String data) {
        try {
            if (secret == null) {
                secret = jdbc.queryForObject(
                        "SELECT value FROM swarna_khata.app_secrets WHERE name = 'session'", String.class)
                        .getBytes(StandardCharsets.UTF_8);
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return encode(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
