package com.swarnakhata.kyc.repository;

import com.swarnakhata.kyc.entity.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByUsernameIgnoreCase(String username);
    List<AppUser> findAllByOrderByUserIdAsc();
    Optional<AppUser> findByEmailIgnoreCase(String email);
    List<AppUser> findByRoleIgnoreCaseAndAccountStatus(String role, String accountStatus);
}
