package com.swarnakhata.kyc.controller;

import com.swarnakhata.kyc.auth.Passwords;
import com.swarnakhata.kyc.auth.SessionTokens;
import com.swarnakhata.kyc.entity.AppUser;
import com.swarnakhata.kyc.repository.AppUserRepository;
import com.swarnakhata.kyc.service.EmailDomainCheck;
import com.swarnakhata.kyc.service.MailService;
import com.swarnakhata.kyc.service.OtpService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+'-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private final AppUserRepository userRepository;

    private final SessionTokens tokens;
    private final OtpService otpService;
    private final MailService mail;
    private final String adminNotifyEmails;
    private final boolean loginOtpRequired;
    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9._-]{3,40}$");
    private static final Pattern MOBILE = Pattern.compile("^[6-9][0-9]{9}$");
    private static final Pattern ZIP = Pattern.compile("^[1-9][0-9]{5}$");

    public AuthController(AppUserRepository userRepository, SessionTokens tokens, OtpService otpService,
                          MailService mail, @Value("${app.admin-notify-email:}") String adminNotifyEmails,
                          @Value("${app.login-otp-required:true}") boolean loginOtpRequired) {
        this.loginOtpRequired = loginOtpRequired;
        this.userRepository = userRepository;
        this.tokens = tokens;
        this.otpService = otpService;
        this.mail = mail;
        this.adminNotifyEmails = adminNotifyEmails;
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, sessionCookie("", 0, request))
                .build();
    }

    private String sessionCookie(String value, long maxAge, HttpServletRequest request) {
        return ResponseCookie.from(SessionTokens.COOKIE, value)
                .httpOnly(true)
                .secure(request.isSecure())
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build()
                .toString();
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody Map<String, String> payload, HttpServletRequest request) {
        String username = payload.get("username");
        String password = payload.get("password");
        if (username == null || password == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Username and password are required.");
        }

        Optional<AppUser> userOpt = userRepository.findByUsernameIgnoreCase(username.trim());
        if (userOpt.isEmpty() || !Passwords.matches(password, userOpt.get().getPassword())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Invalid username or password.");
        }

        AppUser user = userOpt.get();
        if (!"ACTIVE".equalsIgnoreCase(user.getAccountStatus())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(inactiveMessage(user));
        }
        if (!Passwords.isHashed(user.getPassword())) {
            user.setPassword(Passwords.hash(password)); // upgrade old plain-text password
            userRepository.save(user);
        }
        if (otpNeeded(user)) {
            // Password is right: send the code. The session cookie is only given after the code is entered.
            boolean sent = otpService.issue(user.getEmail(), "LOGIN", "Your Swarna Khata login code",
                    "Use this code to finish logging in to Swarna Khata.");
            return ResponseEntity.ok(Map.of("otpRequired", true, "maskedEmail", maskEmail(user.getEmail()),
                    "message", sent ? "A 6-digit code was sent to " + maskEmail(user.getEmail()) + "."
                            : "A code was sent a moment ago to " + maskEmail(user.getEmail()) + ". Use it, or wait a minute to ask for a new one."));
        }
        return startSession(user, request);
    }

    @GetMapping("/users")
    @Cacheable("usersList")
    public List<AppUser> listUsers() {
        return userRepository.findAllByOrderByUserIdAsc();
    }

    @GetMapping("/users/{username}")
    @Cacheable(value = "userByUsername", key = "#username.toLowerCase()")
    public ResponseEntity<AppUser> getUserByUsername(@PathVariable String username) {
        return userRepository.findByUsernameIgnoreCase(username.trim())
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/users")
    @CacheEvict(value = {"usersList", "userByUsername"}, allEntries = true)
    public ResponseEntity<?> createUser(@RequestBody AppUser newUser) {
        if (newUser.getUsername() == null || newUser.getUsername().isBlank()
                || newUser.getPassword() == null || newUser.getPassword().isBlank()
                || newUser.getFullName() == null || newUser.getFullName().isBlank()) {
            return ResponseEntity.badRequest().body("Username, password, and full name are required.");
        }
        if (userRepository.findByUsernameIgnoreCase(newUser.getUsername().trim()).isPresent()) {
            return ResponseEntity.badRequest().body("Username already exists.");
        }
        newUser.setUsername(newUser.getUsername().trim());
        newUser.setFullName(newUser.getFullName().trim());
        String normalizedRole = (newUser.getRole() == null || newUser.getRole().isBlank())
                ? "STAFF"
                : newUser.getRole().toUpperCase();
        if (!"ADMIN".equals(normalizedRole) && !"STAFF".equals(normalizedRole)) {
            return ResponseEntity.badRequest().body("Role must be ADMIN or STAFF.");
        }
        newUser.setRole(normalizedRole);
        newUser.setUserId(null); // always create; never overwrite an existing user
        newUser.setPassword(Passwords.hash(newUser.getPassword()));
        newUser.setCanHardDelete("ADMIN".equals(normalizedRole));
        newUser.setAccountStatus("ACTIVE");   // created by an admin, so no approval step
        String adminGivenEmail = newUser.getEmail() == null ? "" : newUser.getEmail().trim().toLowerCase();
        if (!adminGivenEmail.isEmpty()) {
            if (!EMAIL.matcher(adminGivenEmail).matches()) return ResponseEntity.badRequest().body("Please enter a valid email address.");
            if (userRepository.findByEmailIgnoreCase(adminGivenEmail).isPresent()) return ResponseEntity.badRequest().body("This email is already used by another user.");
            newUser.setEmail(adminGivenEmail);
            newUser.setEmailVerified(true);   // an admin typed it, so login codes can be sent there
        } else {
            newUser.setEmail(null);
            newUser.setEmailVerified(false);
        }
        return ResponseEntity.ok(userRepository.save(newUser));
    }

    /** Every login needs a code, when this person has a confirmed e-mail and the server can send e-mail. */
    private boolean otpNeeded(AppUser user) {
        if (!loginOtpRequired) return false;
        boolean hasEmail = user.getEmail() != null && !user.getEmail().isBlank() && Boolean.TRUE.equals(user.getEmailVerified());
        if (!hasEmail) return false;
        if (!mail.isConfigured()) {
            log.warn("Login code skipped for {}: e-mail is not set up on the server (MAIL_HOST is empty).", user.getUsername());
            return false;
        }
        return true;
    }

    private ResponseEntity<?> startSession(AppUser user, HttpServletRequest request) {
        String token = tokens.create(user.getUsername(), user.getRole());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, sessionCookie(token, SessionTokens.LIFETIME_SECONDS, request))
                .body(user);
    }

    private static String maskEmail(String email) {
        int at = email.indexOf('@');
        if (at < 2) return "***" + email.substring(Math.max(at, 0));
        return email.charAt(0) + "***" + email.substring(at - 1);
    }

    // ---------------------------------------------------------------------------------------------
    //  Self sign-up and email one-time-code login
    // ---------------------------------------------------------------------------------------------

    private static String inactiveMessage(AppUser user) {
        return "PENDING_APPROVAL".equalsIgnoreCase(user.getAccountStatus())
                ? "Your account is waiting for an admin to approve it. You will be able to log in after that."
                : "This account has been disabled. Please contact the admin.";
    }

    private static String cleanEmail(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase();
    }

    /** Admin addresses: every active admin's email plus the ADMIN_NOTIFY_EMAIL setting. */
    private Set<String> adminEmails() {
        Set<String> all = new LinkedHashSet<>();
        for (String e : adminNotifyEmails.split("[,;\\s]+")) {
            if (!e.isBlank()) all.add(e.trim().toLowerCase());
        }
        for (AppUser a : userRepository.findByRoleIgnoreCaseAndAccountStatus("ADMIN", "ACTIVE")) {
            if (a.getEmail() != null && !a.getEmail().isBlank()) all.add(a.getEmail().trim().toLowerCase());
        }
        return all;
    }

    /** Step 1 of sign-up: save the request (no access yet) and email a code to prove the address is theirs. */
    @PostMapping("/signup")
    @CacheEvict(value = {"usersList", "userByUsername"}, allEntries = true)
    public ResponseEntity<?> signup(@RequestBody Map<String, String> payload) {
        String email = cleanEmail(payload.get("email"));
        String fullName = clean(payload.get("fullName"));
        String username = clean(payload.get("username"));
        String password = payload.get("password") == null ? "" : payload.get("password");
        String place = clean(payload.get("place"));
        String mobile = clean(payload.get("mobileNumber")).replaceAll("[\\s-]", "");
        if (mobile.startsWith("+91")) mobile = mobile.substring(3);
        String zip = clean(payload.get("zipCode")).replaceAll("\\s", "");

        if (fullName.isEmpty() || fullName.length() > 150) return ResponseEntity.badRequest().body("Please enter your full name.");
        if (!USERNAME.matcher(username).matches()) return ResponseEntity.badRequest().body("Username must be 3 to 40 letters, digits, dot, dash or underscore (no spaces).");
        if (password.length() < 8 || password.length() > 100) return ResponseEntity.badRequest().body("Password must be at least 8 characters.");
        if (password.equalsIgnoreCase(username)) return ResponseEntity.badRequest().body("Password cannot be the same as the username.");
        if (!EMAIL.matcher(email).matches() || email.length() > 180) return ResponseEntity.badRequest().body("Please enter a valid email address.");
        if (!EmailDomainCheck.domainCanReceiveMail(email)) return ResponseEntity.badRequest().body("This email address cannot receive mail (the domain after @ does not exist). Please check it.");
        if (place.isEmpty() || place.length() > 120) return ResponseEntity.badRequest().body("Please enter where you are from (village or city).");
        if (!MOBILE.matcher(mobile).matches()) return ResponseEntity.badRequest().body("Mobile number must be 10 digits and start with 6, 7, 8 or 9.");
        if (!ZIP.matcher(zip).matches()) return ResponseEntity.badRequest().body("Zip (PIN) code must be 6 digits.");

        final String generic = "A 6-digit code has been sent to " + email + ". Enter it to confirm your email.";
        final String intro = "Use this code to confirm your email for Swarna Khata.";

        Optional<AppUser> byEmail = userRepository.findByEmailIgnoreCase(email);
        if (byEmail.isPresent()) {
            AppUser user = byEmail.get();
            // a half-finished sign-up of the same person can ask for a new code; anyone else gets the same message
            if ("PENDING_APPROVAL".equalsIgnoreCase(user.getAccountStatus()) && !Boolean.TRUE.equals(user.getEmailVerified())) {
                otpService.issue(email, "SIGNUP", "Your Swarna Khata sign-up code", intro);
            }
            return ResponseEntity.ok(generic);
        }
        if (userRepository.findByUsernameIgnoreCase(username).isPresent()) {
            return ResponseEntity.badRequest().body("This username is already taken. Please choose another.");
        }

        AppUser user = new AppUser();
        user.setUsername(username);
        user.setEmail(email);
        user.setFullName(fullName);
        user.setPlace(place);
        user.setMobileNumber(mobile);
        user.setZipCode(zip);
        user.setRole("STAFF");                 // sign-up never gives admin rights
        user.setCanHardDelete(false);
        user.setAccountStatus("PENDING_APPROVAL");
        user.setEmailVerified(false);
        user.setPassword(Passwords.hash(password));
        userRepository.save(user);

        otpService.issue(email, "SIGNUP", "Your Swarna Khata sign-up code", intro);
        return ResponseEntity.ok(generic);
    }

    private static String clean(String s) {
        return s == null ? "" : s.trim();
    }

    /** Step 2 of sign-up: the code proves the email. The account then waits for an admin. */
    @PostMapping("/signup/verify")
    @CacheEvict(value = {"usersList", "userByUsername"}, allEntries = true)
    public ResponseEntity<?> verifySignup(@RequestBody Map<String, String> payload) {
        String email = cleanEmail(payload.get("email"));
        Optional<AppUser> userOpt = userRepository.findByEmailIgnoreCase(email);
        OtpService.Result result = otpService.verify(email, "SIGNUP", payload.get("otp"));
        if (userOpt.isEmpty() || result != OtpService.Result.OK) {
            return otpFailure(result);
        }
        AppUser user = userOpt.get();
        boolean firstTime = !Boolean.TRUE.equals(user.getEmailVerified());
        user.setEmailVerified(true);
        userRepository.save(user);

        if (firstTime && "PENDING_APPROVAL".equalsIgnoreCase(user.getAccountStatus())) {
            notifyAdminsOfSignup(user);
        }
        return ResponseEntity.ok(Map.of("status", user.getAccountStatus(),
                "message", "ACTIVE".equalsIgnoreCase(user.getAccountStatus())
                        ? "Your email is confirmed. You can log in with your username and password (a code is e-mailed each time)."
                        : "Your email is confirmed. An admin must approve your access before you can log in."));
    }

    private void notifyAdminsOfSignup(AppUser user) {
        Set<String> to = adminEmails();
        if (to.isEmpty() || !mail.isConfigured()) {
            log.warn("New sign-up from {} is waiting for approval (no admin email address or no email server is set up).", user.getEmail());
            return;
        }
        String body = "A new user has signed up and confirmed their email.\n\n"
                + "Name:     " + user.getFullName() + "\nUsername: " + user.getUsername() + "\nEmail:    " + user.getEmail()
                + "\nFrom:     " + user.getPlace() + " (PIN " + user.getZipCode() + ")\nMobile:   " + user.getMobileNumber()
                + "\n\nThey cannot log in until you approve them: open Swarna Khata > Admin & Backup > Pending Sign-ups, and press Approve."
                + "\nApproved sign-ups get STAFF access only (view and search).";
        for (String address : to) {
            try {
                mail.send(address, "Swarna Khata: new sign-up waiting for approval", body);
            } catch (RuntimeException e) {
                log.error("Could not email sign-up notice to {}: {}", address, e.getMessage());
            }
        }
    }

    /** Step 2 of login: the e-mailed code. Only possible after the password step has sent a code. */
    @PostMapping("/login/otp/verify")
    public ResponseEntity<?> verifyLoginOtp(@RequestBody Map<String, String> payload, HttpServletRequest request) {
        String username = clean(payload.get("username"));
        Optional<AppUser> userOpt = userRepository.findByUsernameIgnoreCase(username);
        if (userOpt.isEmpty() || userOpt.get().getEmail() == null) {
            return otpFailure(OtpService.Result.EXPIRED_OR_MISSING);
        }
        AppUser user = userOpt.get();
        OtpService.Result result = otpService.verify(user.getEmail(), "LOGIN", payload.get("otp"));
        if (result != OtpService.Result.OK) {
            return otpFailure(result);
        }
        if (!"ACTIVE".equalsIgnoreCase(user.getAccountStatus())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(inactiveMessage(user));
        }
        return startSession(user, request);
    }

    private ResponseEntity<?> otpFailure(OtpService.Result result) {
        String msg = switch (result) {
            case TOO_MANY_TRIES -> "Too many wrong codes. Please ask for a new code.";
            case WRONG -> "That code is not correct. Please try again.";
            default -> "That code is wrong or has expired. Please ask for a new code.";
        };
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(msg);
    }

    // ---- admin only (every /api/auth/users... path is admin only in SessionFilter) ----

    @PutMapping("/users/{userId}/access")
    @CacheEvict(value = {"usersList", "userByUsername"}, allEntries = true)
    public ResponseEntity<?> setAccess(@PathVariable Long userId, @RequestParam("action") String action,
                                       @RequestParam(value = "performedBy", defaultValue = "") String performedBy) {
        AppUser user = userRepository.findById(userId).orElse(null);
        if (user == null) return ResponseEntity.notFound().build();
        if (user.getUsername().equalsIgnoreCase(performedBy)) {
            return ResponseEntity.badRequest().body("You cannot change your own access.");
        }
        String newStatus = switch (action.toUpperCase()) {
            case "APPROVE", "ENABLE" -> "ACTIVE";
            case "REJECT", "DISABLE" -> "DISABLED";
            default -> null;
        };
        if (newStatus == null) return ResponseEntity.badRequest().body("Action must be APPROVE, REJECT, ENABLE or DISABLE.");
        if ("ACTIVE".equals(newStatus) && user.getEmail() != null && !Boolean.TRUE.equals(user.getEmailVerified())) {
            return ResponseEntity.badRequest().body("This user has not confirmed their email yet, so they cannot be approved.");
        }
        boolean wasPending = "PENDING_APPROVAL".equalsIgnoreCase(user.getAccountStatus());
        user.setAccountStatus(newStatus);
        if ("ACTIVE".equals(newStatus)) {
            user.setRole("STAFF");             // approval from here gives non-admin access only
            user.setCanHardDelete(false);
        }
        userRepository.save(user);

        if (wasPending && "ACTIVE".equals(newStatus) && user.getEmail() != null && mail.isConfigured()) {
            try {
                mail.send(user.getEmail(), "Swarna Khata: your access is approved",
                        "Hello " + user.getFullName() + ",\n\nAn admin has approved your access to Swarna Khata."
                                + "\nLog in with your username and password; a code is then e-mailed to you to finish logging in.");
            } catch (RuntimeException e) {
                log.error("Could not email the approval notice to {}: {}", user.getEmail(), e.getMessage());
            }
        }
        return ResponseEntity.ok(user);
    }
}
