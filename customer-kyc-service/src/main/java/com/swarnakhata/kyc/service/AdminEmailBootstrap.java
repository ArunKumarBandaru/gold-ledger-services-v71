package com.swarnakhata.kyc.service;

import com.swarnakhata.kyc.entity.AppUser;
import com.swarnakhata.kyc.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Every login needs an e-mailed code, so every login user needs an e-mail address. The built-in admin
 * ("arun") gets the address in ADMIN_LOGIN_EMAIL at every start-up (so changing it in mail.env changes arun's e-mail).
 */
@Component
public class AdminEmailBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminEmailBootstrap.class);

    private final AppUserRepository users;
    private final String email;

    public AdminEmailBootstrap(AppUserRepository users, @Value("${app.admin-login-email:}") String email) {
        this.users = users;
        this.email = email == null ? "" : email.trim().toLowerCase();
    }

    @Override
    public void run(ApplicationArguments args) {
        if (email.isEmpty()) return;
        Optional<AppUser> admin = users.findByUsernameIgnoreCase("arun");
        if (admin.isEmpty()) return;
        // ADMIN_LOGIN_EMAIL is the source of truth: when it is changed in mail.env, arun's e-mail follows at the next start
        if (email.equalsIgnoreCase(admin.get().getEmail() == null ? "" : admin.get().getEmail().trim())) return;

        Optional<AppUser> holder = users.findByEmailIgnoreCase(email);
        if (holder.isPresent()) {
            AppUser other = holder.get();
            if ("PENDING_APPROVAL".equalsIgnoreCase(other.getAccountStatus())) {
                // an unapproved sign-up with the owner's own address would block it: remove that request
                users.delete(other);
                log.warn("Removed the pending sign-up {} because ADMIN_LOGIN_EMAIL uses the same address.", other.getUsername());
            } else {
                log.warn("ADMIN_LOGIN_EMAIL is already used by user {}; the admin 'arun' was not given an e-mail.", other.getUsername());
                return;
            }
        }
        AppUser a = admin.get();
        String before = a.getEmail();
        a.setEmail(email);
        a.setEmailVerified(true);
        users.save(a);
        log.info("Admin '{}' now logs in with a code sent to {} (was {})", a.getUsername(), email, before);
    }
}
