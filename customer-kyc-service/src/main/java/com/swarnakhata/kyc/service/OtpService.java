package com.swarnakhata.kyc.service;

import com.swarnakhata.kyc.entity.EmailOtp;
import com.swarnakhata.kyc.repository.EmailOtpRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;

/** Creates, emails and checks 6-digit one-time passcodes. */
@Service
public class OtpService {

    private static final Logger log = LoggerFactory.getLogger(OtpService.class);

    static final int VALID_MINUTES = 10;
    static final int MAX_WRONG_TRIES = 5;
    static final int RESEND_AFTER_SECONDS = 60;
    static final int MAX_CODES_PER_HOUR = 5;

    public enum Result { OK, WRONG, EXPIRED_OR_MISSING, TOO_MANY_TRIES }

    private final EmailOtpRepository repository;
    private final MailService mail;
    private final SecureRandom random = new SecureRandom();

    public OtpService(EmailOtpRepository repository, MailService mail) {
        this.repository = repository;
        this.mail = mail;
    }

    /**
     * Sends a new code unless one was sent very recently or too many were sent this hour.
     * Returns true when a code was created (and mailed, or logged when email is not set up).
     */
    @Transactional
    public boolean issue(String email, String purpose, String subject, String intro) {
        String normalized = email.trim().toLowerCase();
        LocalDateTime now = LocalDateTime.now();
        purgeOld();

        var latest = repository.findFirstByEmailIgnoreCaseAndPurposeOrderByCreatedAtDesc(normalized, purpose);
        if (latest.isPresent() && latest.get().getCreatedAt().isAfter(now.minusSeconds(RESEND_AFTER_SECONDS))) {
            return false;
        }
        if (repository.countSentSince(normalized, now.minusHours(1)) >= MAX_CODES_PER_HOUR) {
            return false;
        }

        String code = String.format("%06d", random.nextInt(1_000_000));
        EmailOtp otp = new EmailOtp();
        otp.setEmail(normalized);
        otp.setPurpose(purpose);
        otp.setOtpHash(hash(normalized, purpose, code));
        otp.setExpiresAt(now.plusMinutes(VALID_MINUTES));
        otp.setCreatedAt(now);
        repository.save(otp);

        String body = intro + "\n\nYour one-time code: " + code
                + "\n\nIt is valid for " + VALID_MINUTES + " minutes. Do not share it with anyone."
                + "\nIf you did not ask for this code, you can ignore this email.";
        if (mail.isConfigured()) {
            try {
                mail.send(normalized, subject, body);
            } catch (RuntimeException e) {
                log.error("Could not email the one-time code to {}: {}", normalized, e.getMessage());
            }
        } else {
            // Without an email server nobody could ever log in, so the code goes to the server log instead.
            log.warn("EMAIL IS NOT SET UP (MAIL_HOST is empty). One-time code for {} ({}): {}", normalized, purpose, code);
        }
        return true;
    }

    /** Checks the newest code for this email and purpose. A correct code can be used only once. */
    @Transactional
    public Result verify(String email, String purpose, String code) {
        String normalized = email.trim().toLowerCase();
        var found = repository.findFirstByEmailIgnoreCaseAndPurposeOrderByCreatedAtDesc(normalized, purpose);
        if (found.isEmpty()) return Result.EXPIRED_OR_MISSING;
        EmailOtp otp = found.get();
        if (otp.getConsumed() || otp.getExpiresAt().isBefore(LocalDateTime.now())) return Result.EXPIRED_OR_MISSING;
        if (otp.getAttempts() >= MAX_WRONG_TRIES) return Result.TOO_MANY_TRIES;

        boolean ok = code != null && MessageDigest.isEqual(
                hash(normalized, purpose, code.trim()).getBytes(StandardCharsets.UTF_8),
                otp.getOtpHash().getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            otp.setAttempts(otp.getAttempts() + 1);
            repository.save(otp);
            return otp.getAttempts() >= MAX_WRONG_TRIES ? Result.TOO_MANY_TRIES : Result.WRONG;
        }
        otp.setConsumed(true);
        repository.save(otp);
        return Result.OK;
    }

    /** Removes codes that expired more than a day ago. */
    @Transactional
    public void purgeOld() {
        repository.deleteAll(repository.findByExpiresAtBefore(LocalDateTime.now().minusDays(1)));
    }

    private static String hash(String email, String purpose, String code) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha.digest((email + "|" + purpose + "|" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
