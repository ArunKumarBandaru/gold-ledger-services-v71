package com.swarnakhata.loan.repository;

import com.swarnakhata.loan.entity.PartialPayment;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

public interface PartialPaymentRepository extends JpaRepository<PartialPayment, Long> {
    List<PartialPayment> findByLoanIdOrderByPaymentDateAsc(Long loanId);
    List<PartialPayment> findByLoanIdIn(Collection<Long> loanIds);
    List<PartialPayment> findAllByOrderByPaymentIdAsc();
    List<PartialPayment> findByPaymentDateOrderByPaymentIdAsc(LocalDate paymentDate);
}
