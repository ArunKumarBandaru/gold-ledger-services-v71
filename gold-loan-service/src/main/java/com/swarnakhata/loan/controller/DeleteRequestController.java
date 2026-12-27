package com.swarnakhata.loan.controller;

import com.swarnakhata.loan.entity.DeleteRequest;
import com.swarnakhata.loan.entity.GoldLoan;
import com.swarnakhata.loan.repository.DeleteRequestRepository;
import com.swarnakhata.loan.repository.GoldLoanRepository;
import com.swarnakhata.loan.service.MailService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Permanent delete is confirmed with a one-time code (OTP) e-mailed to the admin who is deleting:
 *  1. POST /api/loans/{id}/delete-otp      sends a 6-digit code to the admin's e-mail
 *  2. POST /api/loans/{id}/delete-confirm  the admin types the code; only then is the item deleted
 * Both are admin only (SessionFilter) and "performedBy" always comes from the session.
 */
@RestController
@RequestMapping("/api/loans")
public class DeleteRequestController {

    private static final Logger log = LoggerFactory.getLogger(DeleteRequestController.class);
    private static final int CODE_VALID_MINUTES = 10;
    private static final int MAX_TRIES = 5;
    private static final int RESEND_AFTER_SECONDS = 60;

    private final DeleteRequestRepository requests;
    private final GoldLoanRepository loans;
    private final GoldLoanController loanController;
    private final MailService mail;
    private final JdbcTemplate jdbc;
    private final String notifyEmails;
    private final SecureRandom random = new SecureRandom();

    public DeleteRequestController(DeleteRequestRepository requests, GoldLoanRepository loans,
                                   GoldLoanController loanController, MailService mail, JdbcTemplate jdbc,
                                   @Value("${app.admin-notify-email:}") String notifyEmails) {
        this.requests = requests;
        this.loans = loans;
        this.loanController = loanController;
        this.mail = mail;
        this.jdbc = jdbc;
        this.notifyEmails = notifyEmails;
    }

    @PostMapping("/{loanId}/delete-otp")
    public synchronized ResponseEntity<?> sendCode(@PathVariable Long loanId, @RequestParam("performedBy") String performedBy) {
        GoldLoan loan = loans.findById(loanId).orElse(null);
        if (loan == null) return ResponseEntity.notFound().build();
        if (loan.getApprovalStatus() != null && !"APPROVED".equalsIgnoreCase(loan.getApprovalStatus())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("This item is waiting for review. Review and approve it before anything else can be done with it.");
        }

        Optional<DeleteRequest> open = requests.findByLoanIdAndStatus(loanId, "PENDING");
        if (open.isPresent() && open.get().getRequestedAt().isAfter(LocalDateTime.now().minusSeconds(RESEND_AFTER_SECONDS))
                && performedBy.equalsIgnoreCase(open.get().getRequestedBy())) {
            return ResponseEntity.ok(Map.of("message", "A code was sent a moment ago. Use it, or wait a minute to ask for a new one.",
                    "sentTo", maskedTargets(performedBy)));
        }
        // a new code replaces any earlier unused one for this item
        open.ifPresent(r -> { r.setStatus("EXPIRED"); requests.save(r); });

        String code = String.format("%06d", random.nextInt(1_000_000));
        DeleteRequest r = new DeleteRequest();
        r.setLoanId(loanId);
        r.setCustomerId(loan.getCustomerId());
        r.setSummary(loanController.describeLoanForRequest(loan));
        r.setRequestedBy(performedBy);
        r.setTokenHash(hash(loanId, performedBy, code));
        r.setTokenExpiresAt(LocalDateTime.now().plusMinutes(CODE_VALID_MINUTES));
        requests.save(r);

        Set<String> to = targetEmails(performedBy);
        int sent = 0;
        if (mail.isConfigured() && !to.isEmpty()) {
            String body = performedBy + ", you asked to PERMANENTLY DELETE this item. It cannot be brought back.\n\n" + r.getSummary()
                    + "\n\nYour delete code: " + code + "\n\nEnter it in the app to confirm. It is valid for " + CODE_VALID_MINUTES + " minutes."
                    + "\nIf you did not ask for this, ignore this e-mail; nothing is deleted without the code.";
            for (String address : to) {
                try {
                    mail.send(address, "Swarna Khata: delete code for Loan #" + loanId, body);
                    sent++;
                } catch (RuntimeException e) {
                    log.error("Could not e-mail the delete code to {}: {}", address, e.getMessage());
                }
            }
        }
        if (sent == 0) {
            // keeps working in a test set-up; the code is only visible to whoever can read the server log
            log.warn("E-mail is not set up or failed. Delete code for Loan #{} (asked by {}): {}", loanId, performedBy, code);
            return ResponseEntity.ok(Map.of("message", "The code could not be e-mailed (check the MAIL_* settings). Ask whoever manages the server to read it from the server log.",
                    "sentTo", List.of()));
        }
        return ResponseEntity.ok(Map.of("message", "A 6-digit delete code was sent to " + String.join(", ", maskedTargets(performedBy)) + ".",
                "sentTo", maskedTargets(performedBy)));
    }

    @PostMapping("/{loanId}/delete-confirm")
    public synchronized ResponseEntity<?> confirm(@PathVariable Long loanId, @RequestParam("performedBy") String performedBy,
                                                  @RequestBody Map<String, String> payload) {
        String code = payload.get("otp") == null ? "" : payload.get("otp").trim();
        GoldLoan current = loans.findById(loanId).orElse(null);
        if (current != null && current.getApprovalStatus() != null && !"APPROVED".equalsIgnoreCase(current.getApprovalStatus())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("This item is waiting for review. Approve it before deleting.");
        }
        DeleteRequest r = requests.findByLoanIdAndStatus(loanId, "PENDING").orElse(null);
        if (r == null || !performedBy.equalsIgnoreCase(r.getRequestedBy())
                || r.getTokenExpiresAt() == null || r.getTokenExpiresAt().isBefore(LocalDateTime.now())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("That code is wrong or has expired. Ask for a new code.");
        }
        if (r.getAttempts() >= MAX_TRIES) {
            r.setStatus("EXPIRED");
            requests.save(r);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Too many wrong codes. Ask for a new code.");
        }
        boolean ok = MessageDigest.isEqual(hash(loanId, performedBy, code).getBytes(StandardCharsets.UTF_8),
                String.valueOf(r.getTokenHash()).getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            r.setAttempts(r.getAttempts() + 1);
            requests.save(r);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("That code is not correct. Please try again.");
        }

        boolean deleted = loanController.executeApprovedHardDelete(loanId, performedBy, performedBy);
        r.setStatus(deleted ? "APPROVED" : "REJECTED");
        r.setDecidedBy(performedBy);
        r.setDecidedAt(LocalDateTime.now());
        r.setTokenHash(null); // a code works once
        requests.save(r);
        if (!deleted) return ResponseEntity.status(HttpStatus.NOT_FOUND).body("The item no longer exists.");
        return ResponseEntity.ok(Map.of("status", "DELETED"));
    }

    /** The admin's own e-mail; when they have none, the addresses in ADMIN_NOTIFY_EMAIL. */
    private Set<String> targetEmails(String username) {
        Set<String> all = new LinkedHashSet<>();
        try {
            all.addAll(jdbc.queryForList("SELECT lower(email) FROM swarna_khata.app_users WHERE lower(username) = lower(?) "
                    + "AND email IS NOT NULL AND email <> ''", String.class, username));
        } catch (RuntimeException e) {
            log.warn("Could not read the admin e-mail address: {}", e.getMessage());
        }
        if (all.isEmpty()) {
            for (String e : notifyEmails.split("[,;\\s]+")) {
                if (!e.isBlank()) all.add(e.trim().toLowerCase());
            }
        }
        return all;
    }

    private List<String> maskedTargets(String username) {
        List<String> out = new ArrayList<>();
        for (String e : targetEmails(username)) {
            int at = e.indexOf('@');
            out.add(at < 2 ? e : e.charAt(0) + "***" + e.substring(at - 1));
        }
        return out;
    }

    private static String hash(Long loanId, String user, String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((loanId + "|" + user.toLowerCase() + "|" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
