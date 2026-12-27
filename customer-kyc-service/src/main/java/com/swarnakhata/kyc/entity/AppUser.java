package com.swarnakhata.kyc.entity;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "app_users", schema = "swarna_khata")
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long userId;

    @Column(nullable = false, unique = true)
    private String username;

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(nullable = false)
    private String password;

    @Column(nullable = false)
    private String fullName;

    @Column(nullable = false)
    private String role = "STAFF";

    @Column(nullable = false)
    private Boolean canHardDelete = false;

    @Column(length = 180)
    private String email;

    @Column(length = 120)
    private String place;

    @Column(length = 15)
    private String mobileNumber;

    @Column(length = 10)
    private String zipCode;

    @Column(nullable = false)
    private String accountStatus = "ACTIVE";

    @Column(nullable = false)
    private Boolean emailVerified = false;

    private LocalDateTime createdAt = LocalDateTime.now();

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public String getFullName() { return fullName; }
    public void setFullName(String fullName) { this.fullName = fullName; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public Boolean getCanHardDelete() { return canHardDelete; }
    public void setCanHardDelete(Boolean canHardDelete) { this.canHardDelete = canHardDelete; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPlace() { return place; }
    public void setPlace(String place) { this.place = place; }
    public String getMobileNumber() { return mobileNumber; }
    public void setMobileNumber(String mobileNumber) { this.mobileNumber = mobileNumber; }
    public String getZipCode() { return zipCode; }
    public void setZipCode(String zipCode) { this.zipCode = zipCode; }
    public String getAccountStatus() { return accountStatus; }
    public void setAccountStatus(String accountStatus) { this.accountStatus = accountStatus; }
    public Boolean getEmailVerified() { return emailVerified; }
    public void setEmailVerified(Boolean emailVerified) { this.emailVerified = emailVerified; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
