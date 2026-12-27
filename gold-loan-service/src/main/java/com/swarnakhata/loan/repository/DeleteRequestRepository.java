package com.swarnakhata.loan.repository;

import com.swarnakhata.loan.entity.DeleteRequest;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface DeleteRequestRepository extends JpaRepository<DeleteRequest, Long> {
    Optional<DeleteRequest> findByLoanIdAndStatus(Long loanId, String status);
}
