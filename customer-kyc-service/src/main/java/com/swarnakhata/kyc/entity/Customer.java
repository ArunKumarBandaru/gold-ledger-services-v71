package com.swarnakhata.kyc.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "customers", schema = "swarna_khata")
public class Customer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long customerId;

    @Column(nullable = false)
    private String name;

    private Integer age;

    private String villageOrCity;

    private String phoneNumber;

    private String referralName;

    @Column(nullable = false, precision = 5, scale = 2)
    private BigDecimal defaultInterestRateMonthly = BigDecimal.valueOf(2.00);

    private String idProofType;          // optional

    @Column(columnDefinition = "TEXT")
    private String idProofFilePath;      // optional

    @Column(length = 12)
    private String aadhaarNumber;        // optional, 12 digits, not unique

    @Column(length = 12)
    private String referralAadhaarNumber; // optional

    private LocalDateTime createdAt = LocalDateTime.now();

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Integer getAge() { return age; }
    public void setAge(Integer age) { this.age = age; }
    public String getVillageOrCity() { return villageOrCity; }
    public void setVillageOrCity(String villageOrCity) { this.villageOrCity = villageOrCity; }
    public String getPhoneNumber() { return phoneNumber; }
    public void setPhoneNumber(String phoneNumber) { this.phoneNumber = phoneNumber; }
    public String getReferralName() { return referralName; }
    public void setReferralName(String referralName) { this.referralName = referralName; }
    public BigDecimal getDefaultInterestRateMonthly() { return defaultInterestRateMonthly; }
    public void setDefaultInterestRateMonthly(BigDecimal defaultInterestRateMonthly) { this.defaultInterestRateMonthly = defaultInterestRateMonthly; }
    public String getIdProofType() { return idProofType; }
    public void setIdProofType(String idProofType) { this.idProofType = idProofType; }
    public String getIdProofFilePath() { return idProofFilePath; }
    public void setIdProofFilePath(String idProofFilePath) { this.idProofFilePath = idProofFilePath; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public String getAadhaarNumber() { return aadhaarNumber; }
    public void setAadhaarNumber(String v) { this.aadhaarNumber = v; }
    public String getReferralAadhaarNumber() { return referralAadhaarNumber; }
    public void setReferralAadhaarNumber(String v) { this.referralAadhaarNumber = v; }
}
