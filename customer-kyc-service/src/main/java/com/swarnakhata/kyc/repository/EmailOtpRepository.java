package com.swarnakhata.kyc.repository;

import com.swarnakhata.kyc.entity.EmailOtp;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface EmailOtpRepository extends JpaRepository<EmailOtp, Long> {

    /** The newest code sent to this email for this purpose. */
    Optional<EmailOtp> findFirstByEmailIgnoreCaseAndPurposeOrderByCreatedAtDesc(String email, String purpose);

    @Query("SELECT COUNT(o) FROM EmailOtp o WHERE LOWER(o.email) = LOWER(:email) AND o.createdAt >= :since")
    long countSentSince(@Param("email") String email, @Param("since") LocalDateTime since);

    List<EmailOtp> findByExpiresAtBefore(LocalDateTime cutoff);
}
