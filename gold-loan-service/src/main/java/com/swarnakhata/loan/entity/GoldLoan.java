package com.swarnakhata.loan.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "gold_loans", schema = "swarna_khata")
public class GoldLoan {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long loanId;

    @Column(nullable = false)
    private Long customerId;

    private String goldDescription;

    @Column(columnDefinition = "TEXT")
    private String goldImageFilePath;

    @Column(nullable = false, precision = 10, scale = 3)
    private BigDecimal goldWeightGrams;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal goldRatePerGram;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal halfWeightValuation;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal principalAmount;

    private String moneyGivenBy;

    @Column(nullable = false, precision = 5, scale = 2)
    private BigDecimal interestRateMonthly;

    @Column(nullable = false)
    private String interestType = "COMPOUND_YEARLY";

    @Column(nullable = false)
    private LocalDate moneyGivenDate;

    private LocalDate goldTakingBackDate;

    @Column(precision = 12, scale = 2)
    private BigDecimal settledAmount;

    @Column(nullable = false)
    private String status;

    @Column(nullable = false)
    private String approvalStatus = "APPROVED";

    private String reviewedBy;

    private LocalDateTime reviewedAt;

    private String storageBoxOrBag;

    private String diaryPageNumber;

    private String createdBy;

    private LocalDateTime createdAt = LocalDateTime.now();

    private String updatedBy;

    private LocalDateTime updatedAt;

    /** When the "one year crossed" e-mail went out (null = not sent yet). */
    private LocalDateTime oneYearAlertSentAt;

    /** When the "Amount limit is crossed" e-mail went out (null = not sent yet). */
    private LocalDateTime amountAlertSentAt;

    public Long getLoanId() { return loanId; }
    public void setLoanId(Long loanId) { this.loanId = loanId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getGoldDescription() { return goldDescription; }
    public void setGoldDescription(String goldDescription) { this.goldDescription = goldDescription; }
    public String getGoldImageFilePath() { return goldImageFilePath; }
    public void setGoldImageFilePath(String goldImageFilePath) { this.goldImageFilePath = goldImageFilePath; }
    public BigDecimal getGoldWeightGrams() { return goldWeightGrams; }
    public void setGoldWeightGrams(BigDecimal goldWeightGrams) { this.goldWeightGrams = goldWeightGrams; }
    public BigDecimal getGoldRatePerGram() { return goldRatePerGram; }
    public void setGoldRatePerGram(BigDecimal goldRatePerGram) { this.goldRatePerGram = goldRatePerGram; }
    public BigDecimal getHalfWeightValuation() { return halfWeightValuation; }
    public void setHalfWeightValuation(BigDecimal halfWeightValuation) { this.halfWeightValuation = halfWeightValuation; }
    public BigDecimal getPrincipalAmount() { return principalAmount; }
    public void setPrincipalAmount(BigDecimal principalAmount) { this.principalAmount = principalAmount; }
    public String getMoneyGivenBy() { return moneyGivenBy; }
    public void setMoneyGivenBy(String moneyGivenBy) { this.moneyGivenBy = moneyGivenBy; }
    public BigDecimal getInterestRateMonthly() { return interestRateMonthly; }
    public void setInterestRateMonthly(BigDecimal interestRateMonthly) { this.interestRateMonthly = interestRateMonthly; }
    public String getInterestType() { return interestType; }
    public void setInterestType(String interestType) { this.interestType = interestType; }
    public LocalDate getMoneyGivenDate() { return moneyGivenDate; }
    public void setMoneyGivenDate(LocalDate moneyGivenDate) { this.moneyGivenDate = moneyGivenDate; }
    public LocalDate getGoldTakingBackDate() { return goldTakingBackDate; }
    public void setGoldTakingBackDate(LocalDate goldTakingBackDate) { this.goldTakingBackDate = goldTakingBackDate; }
    public BigDecimal getSettledAmount() { return settledAmount; }
    public void setSettledAmount(BigDecimal settledAmount) { this.settledAmount = settledAmount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getApprovalStatus() { return approvalStatus; }
    public void setApprovalStatus(String approvalStatus) { this.approvalStatus = approvalStatus; }
    public String getReviewedBy() { return reviewedBy; }
    public void setReviewedBy(String reviewedBy) { this.reviewedBy = reviewedBy; }
    public LocalDateTime getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(LocalDateTime reviewedAt) { this.reviewedAt = reviewedAt; }
    public String getStorageBoxOrBag() { return storageBoxOrBag; }
    public void setStorageBoxOrBag(String storageBoxOrBag) { this.storageBoxOrBag = storageBoxOrBag; }
    public String getDiaryPageNumber() { return diaryPageNumber; }
    public void setDiaryPageNumber(String diaryPageNumber) { this.diaryPageNumber = diaryPageNumber; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public LocalDateTime getOneYearAlertSentAt() { return oneYearAlertSentAt; }
    public void setOneYearAlertSentAt(LocalDateTime v) { this.oneYearAlertSentAt = v; }
    public LocalDateTime getAmountAlertSentAt() { return amountAlertSentAt; }
    public void setAmountAlertSentAt(LocalDateTime v) { this.amountAlertSentAt = v; }
}
