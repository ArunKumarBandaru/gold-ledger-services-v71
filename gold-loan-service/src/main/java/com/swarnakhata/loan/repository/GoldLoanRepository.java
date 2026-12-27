package com.swarnakhata.loan.repository;

import com.swarnakhata.loan.entity.GoldLoan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public interface GoldLoanRepository extends JpaRepository<GoldLoan, Long> {

    // Index-friendly range query for year-wise search (avoids full-table scan from YEAR() function)
    @Query("SELECT g FROM GoldLoan g WHERE g.moneyGivenDate >= :startDate AND g.moneyGivenDate <= :endDate ORDER BY g.moneyGivenDate DESC, g.loanId DESC")
    List<GoldLoan> findByGivenDateRange(@Param("startDate") LocalDate startDate, @Param("endDate") LocalDate endDate);

    // Index-friendly exact day search by pledge/given date
    List<GoldLoan> findByMoneyGivenDateOrderByCreatedAtDescLoanIdDesc(LocalDate moneyGivenDate);

    // Index-friendly day search for newly created records (by created_at timestamp window)
    @Query("SELECT g FROM GoldLoan g WHERE g.createdAt >= :startOfDay AND g.createdAt < :endOfNextDay ORDER BY g.createdAt DESC, g.loanId DESC")
    List<GoldLoan> findByCreatedAtRange(@Param("startOfDay") LocalDateTime startOfDay, @Param("endOfNextDay") LocalDateTime endOfNextDay);

    List<GoldLoan> findAllByOrderByMoneyGivenDateDescLoanIdDesc();

    List<GoldLoan> findByCustomerIdOrderByMoneyGivenDateDescLoanIdDesc(Long customerId);

    List<GoldLoan> findByMoneyGivenDateOrGoldTakingBackDateOrderByLoanIdAsc(LocalDate moneyGivenDate, LocalDate goldTakingBackDate);

    /** Items still with us (not returned, not closed): the ones the daily alerts look at. */
    @Query("SELECT g FROM GoldLoan g WHERE g.goldTakingBackDate IS NULL AND UPPER(g.status) <> 'CLOSED' ORDER BY g.loanId")
    List<GoldLoan> findActiveLoans();
}
