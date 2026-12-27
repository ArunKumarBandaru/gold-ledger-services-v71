package com.swarnakhata.loan.controller;

import com.swarnakhata.loan.entity.AuditLog;
import com.swarnakhata.loan.entity.GoldLoan;
import com.swarnakhata.loan.entity.PartialPayment;
import com.swarnakhata.loan.repository.AuditLogRepository;
import com.swarnakhata.loan.repository.GoldLoanRepository;
import com.swarnakhata.loan.repository.PartialPaymentRepository;
import com.swarnakhata.loan.service.InterestCalculator;
import com.swarnakhata.loan.service.OwnerNotifier;
import com.swarnakhata.loan.service.OwnerNotifier.Mail;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.*;

@RestController
@RequestMapping("/api/loans")
public class GoldLoanController {

    private static final DateTimeFormatter DISPLAY_DATE_FORMAT =
            DateTimeFormatter.ofPattern("dd - MMM - yyyy", Locale.ENGLISH);

    private final GoldLoanRepository repository;
    private final PartialPaymentRepository paymentRepository;
    private final AuditLogRepository auditLogRepository;
    private final RestClient restClient;
    private final OwnerNotifier ownerNotifier;

    @Value("${file.gold-upload-dir}")
    private String goldUploadDir;

    /** Partial payments are switched off for now (PARTIAL_PAYMENTS_ENABLED=true turns them back on). */
    @Value("${app.partial-payments-enabled:false}")
    private boolean partialPaymentsEnabled;

    public GoldLoanController(
            GoldLoanRepository repository,
            PartialPaymentRepository paymentRepository,
            AuditLogRepository auditLogRepository,
            OwnerNotifier ownerNotifier,
            @Value("${customer.service.url}") String customerServiceUrl
    ) {
        this.ownerNotifier = ownerNotifier;
        this.repository = repository;
        this.paymentRepository = paymentRepository;
        this.auditLogRepository = auditLogRepository;
        this.restClient = RestClient.builder()
                .baseUrl(customerServiceUrl)
                // Pass the signed-in user's session on to the KYC service
                .requestInterceptor((request, body, execution) -> {
                    if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes current) {
                        String cookie = current.getRequest().getHeader(HttpHeaders.COOKIE);
                        if (cookie != null) {
                            request.getHeaders().set(HttpHeaders.COOKIE, cookie);
                        }
                    }
                    return execution.execute(request, body);
                })
                .build();
    }

    /** Role of the signed-in user (set by SessionFilter). Public so cache keys can use it. */
    public String viewerRole() {
        RequestAttributes current = RequestContextHolder.getRequestAttributes();
        Object role = current == null ? null : current.getAttribute("skRole", RequestAttributes.SCOPE_REQUEST);
        return "ADMIN".equals(role) ? "ADMIN" : "STAFF";
    }

    /** Staff only see reviewed items. */
    private List<GoldLoan> visibleLoans(List<GoldLoan> loans) {
        if ("ADMIN".equals(viewerRole())) return loans;
        return loans.stream()
                .filter(l -> l.getApprovalStatus() == null || "APPROVED".equalsIgnoreCase(l.getApprovalStatus()))
                .toList();
    }

    private Map<Long, Map<?, ?>> fetchCustomersById() {
        Map<Long, Map<?, ?>> byId = new HashMap<>();
        try {
            List<?> all = restClient.get().uri("/api/customers").retrieve().body(List.class);
            if (all != null) {
                for (Object obj : all) {
                    if (obj instanceof Map<?, ?> c && c.get("customerId") != null) {
                        byId.put(Long.valueOf(String.valueOf(c.get("customerId"))), c);
                    }
                }
            }
        } catch (Exception ignored) {
            // Loans are still listed, just without customer details
        }
        return byId;
    }

    private Map<?, ?> customerRecord(Long customerId) {
        try {
            return restClient.get().uri("/api/customers/{id}", customerId).retrieve().body(Map.class);
        } catch (Exception ignored) {
            return null;     // the e-mail is still sent, just without the customer details
        }
    }

    private String customerNameOf(Long customerId) {
        Map<?, ?> c = customerRecord(customerId);
        return c != null && c.get("name") != null ? String.valueOf(c.get("name")) : "Customer #" + customerId;
    }

    private static String shown(Object v) {
        return v == null || String.valueOf(v).isBlank() ? "-" : String.valueOf(v);
    }

    /** Customer table of the owner e-mails: name, id, place, phone, referral (never Aadhaar numbers). */
    private Mail withCustomerTable(Mail mail, Long customerId) {
        Map<?, ?> c = customerRecord(customerId);
        if (c == null) return mail.table("Customer", "Customer #", String.valueOf(customerId));
        return mail.table("Customer",
                "Name", shown(c.get("name")), "Customer #", String.valueOf(customerId),
                "Village / City", shown(c.get("villageOrCity")), "Phone", shown(c.get("phoneNumber")),
                "Referred by", shown(c.get("referralName")));
    }

    /** Gold item table of the owner e-mails. */
    private Mail withItemTable(Mail mail, GoldLoan loan) {
        return mail.table("Gold item",
                "Loan #", String.valueOf(loan.getLoanId()), "Item", shown(loan.getGoldDescription()),
                "Weight (grams)", String.valueOf(loan.getGoldWeightGrams()), "Principal (Rs)", String.valueOf(loan.getPrincipalAmount()),
                "Interest (per Rs 100 per month)", loan.getInterestRateMonthly() + " (" + loan.getInterestType() + ")",
                "Given on", String.valueOf(loan.getMoneyGivenDate()), "Given by", shown(loan.getMoneyGivenBy()),
                "Box / Bag", shown(loan.getStorageBoxOrBag()), "Status", shown(loan.getStatus()) + " / " + shown(loan.getApprovalStatus()));
    }

    /** The customer table and the gold item table, one after the other. */
    private Mail withCustomerAndItem(Mail mail, GoldLoan loan) {
        return withItemTable(withCustomerTable(mail, loan.getCustomerId()), loan);
    }

    private boolean verifyAdminUser(String username) {
        if (username == null || username.isBlank()) return false;
        try {
            Map<?, ?> userObj = restClient.get()
                    .uri("/api/auth/users/{username}", username.trim())
                    .retrieve()
                    .body(Map.class);
            return userObj != null && "ADMIN".equalsIgnoreCase(String.valueOf(userObj.get("role")));
        } catch (Exception e) {
            return false;
        }
    }

    private void recordAudit(String action, String entityType, Long entityId, String performedBy, String details) {
        AuditLog log = new AuditLog();
        log.setActionType(action);
        log.setEntityType(entityType);
        log.setEntityId(entityId);
        log.setPerformedBy(performedBy != null && !performedBy.isBlank() ? performedBy.trim() : "system");
        log.setDetails(details);
        log.setPerformedAt(LocalDateTime.now());
        auditLogRepository.save(log);
    }

    /**
     * Items wait for an admin's review before anything can be done with them (return, update, payment, delete).
     * Returns the "approve first" answer for such an item, or null when the item is approved.
     */
    private ResponseEntity<?> blockIfNotApproved(GoldLoan loan) {
        String status = loan.getApprovalStatus();
        if (status != null && !"APPROVED".equalsIgnoreCase(status)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("Loan #" + loan.getLoanId()
                    + " is waiting for review. Review and approve it first (open it and choose Review & Approve); "
                    + "until then it cannot be returned, updated, paid or deleted.");
        }
        return null;
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static final java.util.regex.Pattern BOX_DATE_LIKE = java.util.regex.Pattern.compile("^\\d{1,4}[/.\\-]\\d{1,2}[/.\\-]\\d{1,4}$");
    private static final DateTimeFormatter BOX_DATE_FORMAT =
            DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT);

    /** Box / Bag can be any text; if it looks like a date it must be a real date written dd/mm/yyyy. Returns an error message or null. */
    private static String boxNameError(String value) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim();
        if (!BOX_DATE_LIKE.matcher(v).matches()) return null;
        try {
            BOX_DATE_FORMAT.parse(v);
            return null;
        } catch (java.time.format.DateTimeParseException e) {
            return "Box / Bag date '" + v + "' must be a real date written as dd/mm/yyyy, for example 01/12/2026.";
        }
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer", "auditLogs"}, allEntries = true)
    public ResponseEntity<?> createLoan(
            @RequestParam("customerId") Long customerId,
            @RequestParam(value = "goldDescription", required = false) String goldDescription,
            @RequestParam("goldWeightGrams") BigDecimal goldWeightGrams,
            @RequestParam("goldRatePerGram") BigDecimal goldRatePerGram,
            @RequestParam(value = "principalAmount", required = false) BigDecimal principalAmount,
            @RequestParam(value = "moneyGivenBy", required = false) String moneyGivenBy,
            @RequestParam(value = "interestRateMonthly", defaultValue = "2.00") BigDecimal interestRateMonthly,
            @RequestParam(value = "interestType", defaultValue = "COMPOUND_YEARLY") String interestType,
            @RequestParam("moneyGivenDate") LocalDate moneyGivenDate,
            @RequestParam(value = "goldTakingBackDate", required = false) LocalDate goldTakingBackDate,
            @RequestParam(value = "settledAmount", required = false) BigDecimal settledAmount,
            @RequestParam(value = "diaryPageNumber", required = false) String diaryPageNumber,
            @RequestParam(value = "storageBoxOrBag", required = false) String storageBoxOrBag,
            @RequestParam(value = "performedBy", defaultValue = "system") String performedBy,
            @RequestParam(value = "goldImageFile", required = false) MultipartFile goldImageFile
    ) throws IOException {
        if (settledAmount != null && settledAmount.signum() < 0) {
            return ResponseEntity.badRequest().body("Settled Amount cannot be negative.");
        }
        if (!verifyAdminUser(performedBy)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body("Permission denied: Creating new customer gold items is accessible only to ADMIN users.");
        }
        if (settledAmount != null && goldTakingBackDate == null) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date is required when Settled Amount is entered.");
        }
        String boxError = boxNameError(storageBoxOrBag);
        if (boxError != null) {
            return ResponseEntity.badRequest().body(boxError);
        }
        if (goldTakingBackDate != null && goldTakingBackDate.isAfter(LocalDate.now())) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date cannot be a future date.");
        }
        if (goldTakingBackDate != null && goldTakingBackDate.isBefore(moneyGivenDate)) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date cannot be before Money Given Date.");
        }
        if (goldWeightGrams.signum() <= 0 || goldRatePerGram.signum() <= 0
                || (principalAmount != null && principalAmount.signum() <= 0)
                || interestRateMonthly.signum() < 0) {
            return ResponseEntity.badRequest().body("Weight, rate and principal must be positive; interest rate cannot be negative.");
        }

        BigDecimal halfWeightVal = goldWeightGrams
                .divide(BigDecimal.valueOf(2), 3, RoundingMode.HALF_UP)
                .multiply(goldRatePerGram)
                .setScale(2, RoundingMode.HALF_UP);

        GoldLoan loan = new GoldLoan();
        loan.setCustomerId(customerId);
        loan.setGoldDescription(goldDescription);
        loan.setGoldWeightGrams(goldWeightGrams);
        loan.setGoldRatePerGram(goldRatePerGram);
        loan.setHalfWeightValuation(halfWeightVal);
        loan.setPrincipalAmount(principalAmount != null ? principalAmount : halfWeightVal);
        loan.setMoneyGivenBy(moneyGivenBy != null && !moneyGivenBy.isBlank() ? moneyGivenBy.trim() : null);
        loan.setInterestRateMonthly(interestRateMonthly);
        loan.setInterestType(interestType != null ? interestType.toUpperCase() : "COMPOUND_YEARLY");
        loan.setMoneyGivenDate(moneyGivenDate);
        loan.setGoldTakingBackDate(goldTakingBackDate);
        loan.setSettledAmount(settledAmount);
        loan.setDiaryPageNumber(diaryPageNumber != null && !diaryPageNumber.isBlank() ? diaryPageNumber.trim() : null);
        loan.setStorageBoxOrBag(storageBoxOrBag != null && !storageBoxOrBag.isBlank() ? storageBoxOrBag.trim() : null);
        loan.setApprovalStatus("PENDING_REVIEW");
        loan.setStatus(goldTakingBackDate != null ? "CLOSED" : "ACTIVE");
        loan.setCreatedBy(performedBy);
        loan.setCreatedAt(LocalDateTime.now());

        if (goldImageFile != null && !goldImageFile.isEmpty()) {
            Path filePath = saveGoldImage(customerId, goldImageFile);
            loan.setGoldImageFilePath(filePath.toString());
        }

        GoldLoan saved = repository.save(loan);
        recordAudit(
                "CREATE_LOAN",
                "GOLD_LOAN",
                saved.getLoanId(),
                performedBy,
                "Created pledge for Customer #" + customerId + " (" + goldDescription + ", ₹" + saved.getPrincipalAmount() + ")"
        );
        long earlierItems = repository.findByCustomerIdOrderByMoneyGivenDateDescLoanIdDesc(customerId).stream()
                .filter(l -> !l.getLoanId().equals(saved.getLoanId())).count();
        String customerKind = earlierItems == 0 ? "NEW customer (this is the first gold item)"
                : "OLD / existing customer (" + earlierItems + " earlier item" + (earlierItems == 1 ? "" : "s") + ")";
        ownerNotifier.notifyOwner((earlierItems == 0 ? "New customer + gold item" : "Old customer - new gold item")
                        + " - waiting for review (Loan #" + saved.getLoanId() + ")",
                withCustomerAndItem(Mail.intro("A new gold item was added and is waiting for your review and approval.")
                        .table("Summary", "Customer type", customerKind, "Added by", performedBy, "Status", "Pending review"), saved));
        return ResponseEntity.ok(saved);
    }

    @GetMapping("/customer/{customerId}")
    @Cacheable(value = "loansByCustomer", key = "#customerId")
    public List<GoldLoan> getLoansByCustomerId(@PathVariable Long customerId) {
        return repository.findByCustomerIdOrderByMoneyGivenDateDescLoanIdDesc(customerId);
    }

    @PutMapping(value = "/{loanId}/details", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer", "auditLogs"}, allEntries = true)
    public ResponseEntity<?> updateLoanDetails(
            @PathVariable Long loanId,
            @RequestParam(value = "goldDescription", required = false) String goldDescription,
            @RequestParam(value = "goldWeightGrams", required = false) BigDecimal goldWeightGrams,
            @RequestParam(value = "goldRatePerGram", required = false) BigDecimal goldRatePerGram,
            @RequestParam(value = "principalAmount", required = false) BigDecimal principalAmount,
            @RequestParam(value = "interestRateMonthly", required = false) BigDecimal interestRateMonthly,
            @RequestParam(value = "moneyGivenDate", required = false) LocalDate moneyGivenDate,
            @RequestParam(value = "moneyGivenBy", required = false) String moneyGivenBy,
            @RequestParam(value = "customerChanges", required = false) String customerChanges,
            @RequestParam(value = "takingBackDate", required = false) LocalDate takingBackDate,
            @RequestParam(value = "interestType", required = false) String interestType,
            @RequestParam(value = "settledAmount", required = false) BigDecimal settledAmount,
            @RequestParam(value = "diaryPageNumber", required = false) String diaryPageNumber,
            @RequestParam(value = "storageBoxOrBag", required = false) String storageBoxOrBag,
            @RequestParam(value = "performedBy", defaultValue = "system") String performedBy,
            @RequestParam(value = "changeReason", required = false) String changeReason,
            @RequestParam(value = "goldImageFile", required = false) MultipartFile goldImageFile
    ) throws IOException {
        if (settledAmount != null && settledAmount.signum() < 0) {
            return ResponseEntity.badRequest().body("Settled Amount cannot be negative.");
        }
        if (!verifyAdminUser(performedBy)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body("Permission denied: Updating customer and gold loan details is restricted to ADMIN users.");
        }
        if (settledAmount != null && takingBackDate == null) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date is required when Settled Amount is entered.");
        }
        if (takingBackDate != null && takingBackDate.isAfter(LocalDate.now())) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date cannot be a future date.");
        }

        String boxError = boxNameError(storageBoxOrBag);
        if (boxError != null) {
            return ResponseEntity.badRequest().body(boxError);
        }
        GoldLoan loan = repository.findById(loanId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Loan not found"));
        boolean approved = loan.getApprovalStatus() == null || "APPROVED".equalsIgnoreCase(loan.getApprovalStatus());
        boolean returning = takingBackDate != null || settledAmount != null;
        // Details of a waiting item may be corrected, but it cannot be returned or settled until it is approved
        if (returning) {
            ResponseEntity<?> notApproved = blockIfNotApproved(loan);
            if (notApproved != null) return notApproved;
        }

        if (takingBackDate != null && takingBackDate.isBefore(loan.getMoneyGivenDate())) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date cannot be before Money Given Date.");
        }

        // Changes that move the money figures (item / karat, interest type) on an approved, active item
        // need a written reason and send the item back for review.
        List<String> changes = new ArrayList<>();
        String newDesc = goldDescription != null && !goldDescription.isBlank() ? goldDescription.trim() : null;
        String oldDesc = loan.getGoldDescription() == null ? "" : loan.getGoldDescription();
        String newType = interestType != null && !interestType.isBlank() ? interestType.trim().toUpperCase() : null;
        String oldType = loan.getInterestType() == null ? "" : loan.getInterestType();
        boolean descChanged = newDesc != null && !newDesc.equals(oldDesc);
        boolean typeChanged = newType != null && !newType.equals(oldType);
        if (descChanged) changes.add("Item: '" + oldDesc + "' → '" + newDesc + "'");
        if (typeChanged) changes.add("Interest type: " + oldType + " → " + newType);
        // amounts, weight, rate and date
        if ((goldWeightGrams != null && goldWeightGrams.signum() <= 0) || (goldRatePerGram != null && goldRatePerGram.signum() <= 0)
                || (principalAmount != null && principalAmount.signum() <= 0)
                || (interestRateMonthly != null && interestRateMonthly.signum() < 0)) {
            return ResponseEntity.badRequest().body("Weight, gold rate and principal must be positive; interest rate cannot be negative.");
        }
        if (moneyGivenDate != null && moneyGivenDate.isAfter(LocalDate.now())) {
            return ResponseEntity.badRequest().body("Money Given Date cannot be a future date.");
        }
        LocalDate effectiveGiven = moneyGivenDate != null ? moneyGivenDate : loan.getMoneyGivenDate();
        if (takingBackDate != null && takingBackDate.isBefore(effectiveGiven)) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date cannot be before Money Given Date.");
        }
        if (moneyGivenDate != null && !moneyGivenDate.equals(loan.getMoneyGivenDate())) {
            boolean paidBefore = paymentRepository.findByLoanIdOrderByPaymentDateAsc(loanId).stream()
                    .anyMatch(pp -> pp.getPaymentDate() != null && pp.getPaymentDate().isBefore(moneyGivenDate));
            if (paidBefore) {
                return ResponseEntity.badRequest().body("A payment on this item is dated before that Money Given Date.");
            }
        }
        boolean weightChanged = goldWeightGrams != null && goldWeightGrams.compareTo(loan.getGoldWeightGrams()) != 0;
        boolean goldRateChanged = goldRatePerGram != null && (loan.getGoldRatePerGram() == null || goldRatePerGram.compareTo(loan.getGoldRatePerGram()) != 0);
        boolean principalChanged = principalAmount != null && principalAmount.compareTo(loan.getPrincipalAmount()) != 0;
        boolean rateChanged = interestRateMonthly != null && interestRateMonthly.compareTo(loan.getInterestRateMonthly()) != 0;
        boolean givenDateChanged = moneyGivenDate != null && !moneyGivenDate.equals(loan.getMoneyGivenDate());
        String newGivenBy = moneyGivenBy != null ? blankToNull(moneyGivenBy) : null;
        boolean givenByChanged = moneyGivenBy != null && !Objects.equals(newGivenBy, loan.getMoneyGivenBy());
        if (weightChanged) changes.add("Weight: " + loan.getGoldWeightGrams().stripTrailingZeros().toPlainString() + " g → " + goldWeightGrams.stripTrailingZeros().toPlainString() + " g");
        if (goldRateChanged) changes.add("Gold rate/g: ₹" + (loan.getGoldRatePerGram() == null ? "-" : loan.getGoldRatePerGram().stripTrailingZeros().toPlainString()) + " → ₹" + goldRatePerGram.stripTrailingZeros().toPlainString());
        if (principalChanged) changes.add("Principal: ₹" + loan.getPrincipalAmount().stripTrailingZeros().toPlainString() + " → ₹" + principalAmount.stripTrailingZeros().toPlainString());
        if (rateChanged) changes.add("Interest rate: " + loan.getInterestRateMonthly().stripTrailingZeros().toPlainString() + " → " + interestRateMonthly.stripTrailingZeros().toPlainString() + " per ₹100/month");
        if (givenDateChanged) changes.add("Given date: " + loan.getMoneyGivenDate() + " → " + moneyGivenDate);
        if (givenByChanged) changes.add("Money given by: '" + (loan.getMoneyGivenBy() == null ? "" : loan.getMoneyGivenBy()) + "' → '" + (newGivenBy == null ? "" : newGivenBy) + "'");
        boolean customerChanged = customerChanges != null && !customerChanges.isBlank();
        if (customerChanged) changes.add("Customer: " + customerChanges.trim());
        boolean imageChanged = goldImageFile != null && !goldImageFile.isEmpty();
        boolean activeNow = !"CLOSED".equalsIgnoreCase(loan.getStatus());
        // Any change except Box/Bag and diary page (storage references) sends an approved item back for review
        boolean reviewWorthy = descChanged || typeChanged || weightChanged || goldRateChanged || principalChanged
                || rateChanged || givenDateChanged || givenByChanged || customerChanged || imageChanged;
        boolean sendBackForReview = approved && activeNow && reviewWorthy;
        String reason = changeReason == null ? "" : changeReason.trim();
        if (sendBackForReview) {
            if (reason.length() < 3) {
                return ResponseEntity.badRequest().body("Give a reason for changing an approved item "
                        + "(it will go back to Pending Review).");
            }
            if (returning) {
                return ResponseEntity.badRequest().body("Save the item changes first and get them approved, then return the gold.");
            }
        }
        if (diaryPageNumber != null && !Objects.equals(blankToNull(diaryPageNumber), loan.getDiaryPageNumber())) {
            changes.add("Diary page: '" + (loan.getDiaryPageNumber() == null ? "" : loan.getDiaryPageNumber()) + "' → '" + diaryPageNumber.trim() + "'");
        }
        if (storageBoxOrBag != null && !Objects.equals(blankToNull(storageBoxOrBag), loan.getStorageBoxOrBag())) {
            changes.add("Box/Bag: '" + (loan.getStorageBoxOrBag() == null ? "" : loan.getStorageBoxOrBag()) + "' → '" + storageBoxOrBag.trim() + "'");
        }
        if (goldImageFile != null && !goldImageFile.isEmpty()) changes.add("Gold image replaced");

        if (goldDescription != null && !goldDescription.isBlank()) {
            loan.setGoldDescription(goldDescription.trim());
        }
        loan.setGoldTakingBackDate(takingBackDate);
        loan.setSettledAmount(settledAmount);
        if (diaryPageNumber != null) {
            loan.setDiaryPageNumber(diaryPageNumber.isBlank() ? null : diaryPageNumber.trim());
        }
        if (storageBoxOrBag != null && verifyAdminUser(performedBy)) {
            loan.setStorageBoxOrBag(storageBoxOrBag.isBlank() ? null : storageBoxOrBag.trim());
        }
        if (interestType != null && !interestType.isBlank()) {
            loan.setInterestType(interestType.toUpperCase());
        }
        if (goldWeightGrams != null) loan.setGoldWeightGrams(goldWeightGrams);
        if (goldRatePerGram != null) loan.setGoldRatePerGram(goldRatePerGram);
        if (principalAmount != null) loan.setPrincipalAmount(principalAmount);
        if (interestRateMonthly != null) loan.setInterestRateMonthly(interestRateMonthly);
        if (moneyGivenDate != null) loan.setMoneyGivenDate(moneyGivenDate);
        if (moneyGivenBy != null) loan.setMoneyGivenBy(newGivenBy);
        if ((weightChanged || goldRateChanged) && loan.getGoldRatePerGram() != null) {
            loan.setHalfWeightValuation(loan.getGoldWeightGrams()
                    .divide(BigDecimal.valueOf(2), 3, RoundingMode.HALF_UP)
                    .multiply(loan.getGoldRatePerGram()).setScale(2, RoundingMode.HALF_UP));
        }
        // new figures: let the owner alerts fire again for them
        if (weightChanged || goldRateChanged || principalChanged || rateChanged || descChanged || typeChanged || givenDateChanged) {
            loan.setAmountAlertSentAt(null);
        }
        if (givenDateChanged) loan.setOneYearAlertSentAt(null);
        loan.setStatus(takingBackDate != null ? "CLOSED" : "ACTIVE");
        if (sendBackForReview) {
            loan.setApprovalStatus("PENDING_REVIEW");
            loan.setReviewedBy(null);
            loan.setReviewedAt(null);
        }
        loan.setUpdatedBy(performedBy);
        loan.setUpdatedAt(LocalDateTime.now());

        if (goldImageFile != null && !goldImageFile.isEmpty()) {
            Path filePath = saveGoldImage(loan.getCustomerId(), goldImageFile);
            loan.setGoldImageFilePath(filePath.toString());
        }

        repository.save(loan);
        recordAudit(
                "UPDATE_LOAN",
                "GOLD_LOAN",
                loanId,
                performedBy,
                "Updated loan #" + loanId + (takingBackDate != null ? " (Returned: " + takingBackDate + ", Settled: ₹" + settledAmount + ")" : "")
                        + (changes.isEmpty() ? "" : ". Changes: " + String.join("; ", changes))
                        + (reason.isEmpty() ? "" : ". Reason: " + reason)
                        + (sendBackForReview ? ". Sent back to Pending Review." : "")
        );
        if (!changes.isEmpty() || takingBackDate != null) {
            List<String> changeRows = new ArrayList<>();
            for (String c : changes) {
                if (c.startsWith("Customer: ")) {               // customer fields: "Name: 'a' -> 'b'; Age: 30 -> 31"
                    for (String part : c.substring("Customer: ".length()).split("; ")) changeRows.add("Customer " + part);
                } else {
                    changeRows.add(c);
                }
            }
            Mail edited = Mail.intro(sendBackForReview ? "An item was edited and is back in Pending Review. It needs your approval again."
                            : "An item was edited.")
                    .table("Summary", "Edited by", performedBy, "Reason", reason,
                            "Status", sendBackForReview ? "Pending review (approve again)" : shown(loan.getApprovalStatus()))
                    .changes("What changed", changeRows);
            if (takingBackDate != null) {
                edited.table("Return", "Gold returned on", String.valueOf(takingBackDate),
                        "Amount received (settled, Rs)", settledAmount == null ? "not entered" : settledAmount.toPlainString());
            }
            ownerNotifier.notifyOwner((sendBackForReview ? "Item edited - sent back for review (Loan #" : "Item edited (Loan #") + loanId + ")",
                    withCustomerAndItem(edited, loan));
        }
        return ResponseEntity.ok(enrichLoanWithInterest(loan));
    }

    @PutMapping("/{loanId}/review-approve")
    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer", "auditLogs"}, allEntries = true)
    public ResponseEntity<?> reviewAndApproveLoan(
            @PathVariable Long loanId,
            @RequestParam(value = "storageBoxOrBag", required = false) String storageBoxOrBag,
            @RequestParam("performedBy") String performedBy
    ) {
        if (!verifyAdminUser(performedBy)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body("Permission denied: Only ADMIN users can review and approve items.");
        }
        GoldLoan loan = repository.findById(loanId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Loan not found"));

        String boxError = boxNameError(storageBoxOrBag);
        if (boxError != null) {
            return ResponseEntity.badRequest().body(boxError);
        }
        boolean boxGiven = storageBoxOrBag != null && !storageBoxOrBag.isBlank();
        boolean boxAlreadySet = loan.getStorageBoxOrBag() != null && !loan.getStorageBoxOrBag().isBlank();
        if (!boxGiven && !boxAlreadySet) {
            return ResponseEntity.badRequest()
                    .body("Assign a Box / Bag location before approving this item.");
        }

        loan.setApprovalStatus("APPROVED");
        loan.setReviewedBy(performedBy.trim());
        loan.setReviewedAt(LocalDateTime.now());
        if (storageBoxOrBag != null && !storageBoxOrBag.isBlank()) {
            loan.setStorageBoxOrBag(storageBoxOrBag.trim());
        }
        loan.setUpdatedBy(performedBy.trim());
        loan.setUpdatedAt(LocalDateTime.now());
        repository.save(loan);

        recordAudit("REVIEW_APPROVE_LOAN", "GOLD_LOAN", loanId, performedBy,
                "Reviewed & approved Loan #" + loanId + (loan.getStorageBoxOrBag() != null ? " (Box/Bag: " + loan.getStorageBoxOrBag() + ")" : ""));
        ownerNotifier.notifyOwner("Item reviewed and approved (Loan #" + loanId + ")",
                withCustomerAndItem(Mail.intro("An item was reviewed and approved.")
                        .table("Summary", "Approved by", performedBy.trim(), "Box / Bag", shown(loan.getStorageBoxOrBag())), loan));
        return ResponseEntity.ok(enrichLoanWithInterest(loan));
    }

    @PutMapping("/{loanId}/box-bag")
    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer", "auditLogs"}, allEntries = true)
    public ResponseEntity<?> updateBoxOrBag(
            @PathVariable Long loanId,
            @RequestParam(value = "storageBoxOrBag", required = false) String storageBoxOrBag,
            @RequestParam("performedBy") String performedBy
    ) {
        if (!verifyAdminUser(performedBy)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body("Permission denied: Only ADMIN users can view or update Box/Bag storage info.");
        }
        String boxError = boxNameError(storageBoxOrBag);
        if (boxError != null) {
            return ResponseEntity.badRequest().body(boxError);
        }
        GoldLoan loan = repository.findById(loanId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Loan not found"));

        loan.setStorageBoxOrBag(storageBoxOrBag != null && !storageBoxOrBag.isBlank() ? storageBoxOrBag.trim() : null);
        loan.setUpdatedBy(performedBy.trim());
        loan.setUpdatedAt(LocalDateTime.now());
        repository.save(loan);

        recordAudit("UPDATE_BOX_BAG", "GOLD_LOAN", loanId, performedBy,
                "Updated Box/Bag for Loan #" + loanId + " to: " + (loan.getStorageBoxOrBag() != null ? loan.getStorageBoxOrBag() : "Unassigned"));
        return ResponseEntity.ok(enrichLoanWithInterest(loan));
    }

    @PutMapping("/{loanId}/taking-back-date")
    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer", "auditLogs"}, allEntries = true)
    public ResponseEntity<?> updateTakingBackDate(
            @PathVariable Long loanId,
            @RequestParam(value = "takingBackDate", required = false) LocalDate takingBackDate,
            @RequestParam(value = "interestType", required = false) String interestType,
            @RequestParam(value = "settledAmount", required = false) BigDecimal settledAmount,
            @RequestParam(value = "performedBy", defaultValue = "system") String performedBy
    ) {
        if (settledAmount != null && settledAmount.signum() < 0) {
            return ResponseEntity.badRequest().body("Settled Amount cannot be negative.");
        }
        if (settledAmount != null && takingBackDate == null) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date is required when Settled Amount is entered.");
        }
        if (takingBackDate != null && takingBackDate.isAfter(LocalDate.now())) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date cannot be a future date.");
        }

        GoldLoan loan = repository.findById(loanId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Loan not found"));
        ResponseEntity<?> notApproved = blockIfNotApproved(loan);
        if (notApproved != null) return notApproved;

        if (takingBackDate != null && takingBackDate.isBefore(loan.getMoneyGivenDate())) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date cannot be before Money Given Date.");
        }

        loan.setGoldTakingBackDate(takingBackDate);
        loan.setSettledAmount(settledAmount);
        if (interestType != null && !interestType.isBlank()) {
            loan.setInterestType(interestType.toUpperCase());
        }
        loan.setStatus(takingBackDate != null ? "CLOSED" : "ACTIVE");
        loan.setUpdatedBy(performedBy);
        loan.setUpdatedAt(LocalDateTime.now());
        repository.save(loan);

        recordAudit(
                "UPDATE_RETURN_DATE",
                "GOLD_LOAN",
                loanId,
                performedBy,
                "Updated return date to " + takingBackDate + ", settledAmount=₹" + settledAmount
        );
        return ResponseEntity.ok(enrichLoanWithInterest(loan));
    }

    @PostMapping("/{loanId}/partial-payments")
    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer", "auditLogs"}, allEntries = true)
    public ResponseEntity<?> recordPartialPayment(
            @PathVariable Long loanId,
            @RequestParam("amount") BigDecimal amount,
            @RequestParam("paymentDate") LocalDate paymentDate,
            @RequestParam(value = "notes", required = false) String notes,
            @RequestParam(value = "performedBy", defaultValue = "system") String performedBy
    ) {
        if (!partialPaymentsEnabled) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Partial payments are switched off for now.");
        }
        GoldLoan loan = repository.findById(loanId).orElse(null);
        if (loan == null) {
            return ResponseEntity.notFound().build();
        }
        ResponseEntity<?> notApproved = blockIfNotApproved(loan);
        if (notApproved != null) return notApproved;
        if ("CLOSED".equalsIgnoreCase(loan.getStatus())) {
            return ResponseEntity.badRequest().body("This gold item has already been returned.");
        }
        if (paymentDate.isAfter(LocalDate.now()) || paymentDate.isBefore(loan.getMoneyGivenDate())) {
            return ResponseEntity.badRequest().body("Payment date must be between the Money Given Date and today.");
        }
        if (amount.signum() <= 0) {
            return ResponseEntity.badRequest().body("Payment amount must be greater than zero.");
        }
        PartialPayment payment = new PartialPayment();
        payment.setLoanId(loanId);
        payment.setPaidAmount(amount);
        payment.setPaymentDate(paymentDate);
        payment.setNotes(notes);
        PartialPayment saved = paymentRepository.save(payment);

        recordAudit(
                "PARTIAL_PAYMENT",
                "GOLD_LOAN",
                loanId,
                performedBy,
                "Recorded partial payment of ₹" + amount + " on " + paymentDate
        );
        return ResponseEntity.ok(saved);
    }

    /** Partial payments of one loan, oldest first (read only; used by the details screen). */
    @GetMapping("/{loanId}/partial-payments")
    public List<PartialPayment> getPartialPayments(@PathVariable Long loanId) {
        return paymentRepository.findByLoanIdOrderByPaymentDateAsc(loanId);
    }

    @GetMapping("/{loanId}/gold-image")
    public ResponseEntity<Resource> viewGoldImage(@PathVariable Long loanId) throws IOException {
        GoldLoan loan = repository.findById(loanId).orElse(null);
        if (loan == null || loan.getGoldImageFilePath() == null) {
            return ResponseEntity.notFound().build();
        }

        Path path = resolveGoldImage(loan.getGoldImageFilePath());
        if (path == null) {
            return ResponseEntity.notFound().build();
        }
        Resource resource = new UrlResource(path.toUri());

        String contentType = Files.probeContentType(path);
        if (contentType == null) {
            String lower = path.getFileName().toString().toLowerCase();
            if (lower.endsWith(".png")) contentType = MediaType.IMAGE_PNG_VALUE;
            else if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) contentType = MediaType.IMAGE_JPEG_VALUE;
            else if (lower.endsWith(".gif")) contentType = MediaType.IMAGE_GIF_VALUE;
            else if (lower.endsWith(".webp")) contentType = "image/webp";
            else contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }

        // Show only real images in the browser; anything else (HTML, SVG, ...) is downloaded.
        boolean safeImage = contentType.startsWith("image/") && !contentType.startsWith("image/svg");
        if (!safeImage) {
            contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        (safeImage ? "inline" : "attachment") + "; filename=\"" + path.getFileName().toString() + "\"")
                .body(resource);
    }

    @PutMapping("/{loanId}/settle")
    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer", "auditLogs"}, allEntries = true)
    public ResponseEntity<?> settleLoan(
            @PathVariable Long loanId,
            @RequestParam("takingBackDate") LocalDate takingBackDate,
            @RequestParam(value = "settledAmount", required = false) BigDecimal settledAmount,
            @RequestParam(value = "performedBy", defaultValue = "system") String performedBy
    ) {
        if (settledAmount != null && settledAmount.signum() < 0) {
            return ResponseEntity.badRequest().body("Settled Amount cannot be negative.");
        }
        if (takingBackDate != null && takingBackDate.isAfter(LocalDate.now())) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date cannot be a future date.");
        }

        GoldLoan loan = repository.findById(loanId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Loan not found"));
        ResponseEntity<?> notApproved = blockIfNotApproved(loan);
        if (notApproved != null) return notApproved;

        if (takingBackDate != null && takingBackDate.isBefore(loan.getMoneyGivenDate())) {
            return ResponseEntity.badRequest().body("Gold Taking Back Date cannot be before Money Given Date.");
        }

        if ("CLOSED".equalsIgnoreCase(loan.getStatus())) {
            return ResponseEntity.badRequest().body("This gold item has already been returned.");
        }

        loan.setGoldTakingBackDate(takingBackDate);
        if (settledAmount != null) {
            loan.setSettledAmount(settledAmount);
        }
        loan.setStatus("CLOSED");
        loan.setUpdatedBy(performedBy);
        loan.setUpdatedAt(LocalDateTime.now());
        repository.save(loan);

        recordAudit(
                "SETTLE_LOAN",
                "GOLD_LOAN",
                loanId,
                performedBy,
                "Returned gold on " + takingBackDate + " with settledAmount=₹" + settledAmount
        );
        Map<String, Object> snap = enrichLoanWithInterest(loan);
        String payable = String.valueOf(snap.get("totalPayable"));
        String difference = "-";
        try {
            if (settledAmount != null && snap.get("totalPayable") != null) {
                BigDecimal d = new BigDecimal(payable).subtract(settledAmount);
                difference = d.signum() > 0 ? "Rs " + d.setScale(2, RoundingMode.HALF_UP) + " less than principal + interest"
                        : d.signum() == 0 ? "Exact amount" : "Rs " + d.negate().setScale(2, RoundingMode.HALF_UP) + " more than principal + interest";
            }
        } catch (NumberFormatException ignored) {
            // the difference line is only a convenience
        }
        ownerNotifier.notifyOwner("Gold returned - item settled (Loan #" + loanId + ")",
                withCustomerAndItem(Mail.intro("The gold was returned and the item is settled.")
                        .table("Settlement", "Gold returned on", String.valueOf(takingBackDate), "Recorded by", performedBy,
                                "Principal + interest on that day (Rs)", payable,
                                "Amount received (Rs)", settledAmount == null ? "not entered" : settledAmount.toPlainString(),
                                "Difference", difference), loan));
        return ResponseEntity.ok(snap);
    }

    /**
     * Deletes one item for good. Only called once an admin has approved a delete request
     * (see DeleteRequestController); there is no longer a way to delete directly.
     */
    @Transactional
    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer", "auditLogs"}, allEntries = true)
    public boolean executeApprovedHardDelete(Long loanId, String requestedBy, String approvedBy) {
        GoldLoan loan = repository.findById(loanId).orElse(null);
        if (loan == null) {
            return false;
        }

        Map<String, Object> deleteSnapshot = enrichLoanWithInterest(loan); // interest figures as of today, before the payments are removed
        String summaryDetails = "Permanently deleted Loan #" + loanId + " (Customer #" + loan.getCustomerId()
                + ", Item: " + loan.getGoldDescription() + ", Principal: ₹" + loan.getPrincipalAmount()
                + ", Weight: " + loan.getGoldWeightGrams() + "g, Given on: " + loan.getMoneyGivenDate()
                + ", Status: " + loan.getStatus() + ", Box/Bag: " + loan.getStorageBoxOrBag()
                + ", Interest so far: ₹" + deleteSnapshot.get("calculatedInterest")
                + ", Principal + Interest: ₹" + deleteSnapshot.get("totalPayable")
                + ", Partial paid: ₹" + deleteSnapshot.get("partialPaidTotal")
                + ", Requested by: " + requestedBy + ", Approved by: " + approvedBy + ")";

        paymentRepository.deleteAll(paymentRepository.findByLoanIdOrderByPaymentDateAsc(loanId));
        repository.delete(loan);
        recordAudit("HARD_DELETE_LOAN", "GOLD_LOAN", loanId, approvedBy, summaryDetails);
        ownerNotifier.notifyOwner("Item record deleted (Loan #" + loanId + ")",
                withItemTable(withCustomerTable(Mail.intro("The record of this gold item was deleted. The customer stays in the system.")
                        .table("Summary", "Requested by", requestedBy, "Approved with the code by", approvedBy), loan.getCustomerId()), loan)
                        .table("Figures at deletion", "Interest so far (Rs)", String.valueOf(deleteSnapshot.get("calculatedInterest")),
                                "Principal + interest (Rs)", String.valueOf(deleteSnapshot.get("totalPayable")),
                                "Partial paid (Rs)", String.valueOf(deleteSnapshot.get("partialPaidTotal"))));

        // Remove the image only after the database deletes have been issued.
        if (loan.getGoldImageFilePath() != null && !loan.getGoldImageFilePath().isBlank()) {
            try {
                Files.deleteIfExists(Paths.get(loan.getGoldImageFilePath()));
            } catch (IOException ignored) {
            }
        }
        return true;
    }

    /** Short text for the delete-approval e-mail and the Admin list. */
    public String describeLoanForRequest(GoldLoan loan) {
        Map<String, Object> snap = enrichLoanWithInterest(loan);
        return "Loan #" + loan.getLoanId() + " (Customer #" + loan.getCustomerId() + "), Item: " + loan.getGoldDescription()
                + ", Weight: " + loan.getGoldWeightGrams() + "g, Principal: ₹" + loan.getPrincipalAmount()
                + ", Given on: " + loan.getMoneyGivenDate() + ", Status: " + loan.getStatus()
                + ", Principal + Interest: ₹" + snap.get("totalPayable");
    }

    @PostMapping("/cache/clear")
    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer", "auditLogs"}, allEntries = true)
    public ResponseEntity<Map<String, String>> clearLoanCaches() {
        return ResponseEntity.ok(Collections.singletonMap("status", "Caffeine cache cleared."));
    }

    /** One audit row as the screens see it: customer number added, loan numbers in the text replaced by the customer number. */
    public record AuditView(Long auditId, String actionType, String entityType, Long entityId, Long customerId,
                            String customerName, String performedBy, String details, LocalDateTime performedAt) {}

    private static final java.util.regex.Pattern CUSTOMER_REF = java.util.regex.Pattern.compile("Customer #(\\d+)");

    private List<AuditView> toAuditViews(List<AuditLog> logs) {
        Set<Long> loanIds = new HashSet<>();
        for (AuditLog a : logs) {
            if (a.getEntityId() != null && "GOLD_LOAN".equals(a.getEntityType())) loanIds.add(a.getEntityId());
        }
        Map<Long, Long> customerByLoan = new HashMap<>();
        if (!loanIds.isEmpty()) {
            for (GoldLoan l : repository.findAllById(loanIds)) customerByLoan.put(l.getLoanId(), l.getCustomerId());
            // Deleted loans no longer exist; their delete record names the customer.
            for (AuditLog d : auditLogRepository.findByActionTypeOrderByPerformedAtDesc("HARD_DELETE_LOAN")) {
                if (d.getEntityId() != null && !customerByLoan.containsKey(d.getEntityId())) {
                    java.util.regex.Matcher m = CUSTOMER_REF.matcher(String.valueOf(d.getDetails()));
                    if (m.find()) customerByLoan.put(d.getEntityId(), Long.valueOf(m.group(1)));
                }
            }
        }
        Map<Long, Map<?, ?>> customerRecords = fetchCustomersById();
        List<AuditView> out = new ArrayList<>();
        for (AuditLog a : logs) {
            String details = a.getDetails() == null ? "" : a.getDetails();
            Long cid = null;
            if (a.getEntityId() != null && "GOLD_LOAN".equals(a.getEntityType())) cid = customerByLoan.get(a.getEntityId());
            if (cid == null) {
                java.util.regex.Matcher m = CUSTOMER_REF.matcher(details);
                if (m.find()) cid = Long.valueOf(m.group(1));
            }
            String shown = details;
            if ("HARD_DELETE_LOAN".equals(a.getActionType())) {
                shown = details.replaceFirst("^Permanently deleted Loan #(\\d+) \\(Customer #(\\d+)",
                        "Permanently deleted item of Customer #$2 (Loan #$1");
            } else if (cid != null) {
                shown = details.replaceAll("(?i)\\bloan #\\d+", "Customer #" + cid);
                if (!CUSTOMER_REF.matcher(shown).find()) shown = shown + " (Customer #" + cid + ")";
            }
            Map<?, ?> rec = cid == null ? null : customerRecords.get(cid);
            String customerName = rec == null || rec.get("name") == null ? null : String.valueOf(rec.get("name"));
            out.add(new AuditView(a.getAuditId(), a.getActionType(), a.getEntityType(), a.getEntityId(), cid,
                    customerName, a.getPerformedBy(), shown, a.getPerformedAt()));
        }
        return out;
    }

    /** No dates: the 10 most recent events. With from / to: everything inserted, updated or deleted in that date range. */
    @GetMapping("/audit-logs")
    public List<AuditView> getAuditLogs(@RequestParam(value = "from", required = false) LocalDate from,
                                       @RequestParam(value = "to", required = false) LocalDate to) {
        if (from == null && to == null) {
            return toAuditViews(auditLogRepository.findTop10ByOrderByPerformedAtDesc());
        }
        LocalDate start = from != null ? from : to;
        LocalDate end = to != null ? to : from;
        if (end.isBefore(start)) {
            LocalDate swap = start;
            start = end;
            end = swap;
        }
        return toAuditViews(auditLogRepository
                .findByPerformedAtGreaterThanEqualAndPerformedAtLessThanOrderByPerformedAtDesc(
                        start.atStartOfDay(), end.plusDays(1).atStartOfDay())
                .stream().limit(2000).toList());
    }

    /** Every item removed with "Delete Permanently", newest first (admin only, enforced in SessionFilter). */
    @GetMapping("/deleted-records")
    public List<AuditView> getDeletedRecords() {
        return toAuditViews(auditLogRepository.findByActionTypeOrderByPerformedAtDesc("HARD_DELETE_LOAN")
                .stream().limit(5000).toList());
    }

    @GetMapping("/backup/sql/full")
    public ResponseEntity<byte[]> downloadFullSqlBackup() {
        StringBuilder sb = new StringBuilder();
        sb.append("-- =====================================================================\n");
        sb.append("-- Swarna Khata FULL Database SQL Backup (So Far)\n");
        sb.append("-- Generated at: ").append(LocalDateTime.now()).append("\n");
        sb.append("-- =====================================================================\n\n");
        sb.append("CREATE SCHEMA IF NOT EXISTS swarna_khata;\n\n");

        sb.append("-- 1. CUSTOMERS\n");
        try {
            List<?> customers = restClient.get().uri("/api/customers").retrieve().body(List.class);
            if (customers != null) {
                for (Object obj : customers) {
                    if (obj instanceof Map<?, ?> c) {
                        sb.append(String.format(
                                "INSERT INTO swarna_khata.customers (customer_id, name, age, village_or_city, phone_number, referral_name, default_interest_rate_monthly, id_proof_type, id_proof_file_path, aadhaar_number, referral_aadhaar_number) VALUES (%s, '%s', %s, %s, %s, %s, %s, %s, %s, %s, %s) ON CONFLICT (customer_id) DO NOTHING;\n",
                                c.get("customerId"),
                                escapeSql(strOrNull(c.get("name"))),
                                c.get("age") != null ? c.get("age") : "NULL",
                                sqlStrOrNull(c.get("villageOrCity")),
                                sqlStrOrNull(c.get("phoneNumber")),
                                sqlStrOrNull(c.get("referralName")),
                                c.get("defaultInterestRateMonthly") != null ? c.get("defaultInterestRateMonthly") : "2.00",
                                sqlStrOrNull(c.get("idProofType")),
                                sqlStrOrNull(c.get("idProofFilePath")),
                                sqlStrOrNull(c.get("aadhaarNumber")),
                                sqlStrOrNull(c.get("referralAadhaarNumber"))
                        ));
                    }
                }
            }
        } catch (Exception e) {
            sb.append("-- Warning: Could not fetch customers from KYC service: ")
                    .append(String.valueOf(e.getMessage()).replaceAll("[\\r\\n]+", " "))
                    .append("\n");
        }
        sb.append("\n");

        sb.append("-- 2. GOLD LOANS\n");
        List<GoldLoan> loans = repository.findAllByOrderByMoneyGivenDateDescLoanIdDesc();
        for (GoldLoan l : loans) {
            sb.append(formatGoldLoanInsert(l)).append("\n");
        }
        sb.append("\n");

        sb.append("-- 3. PARTIAL PAYMENTS\n");
        List<PartialPayment> payments = paymentRepository.findAllByOrderByPaymentIdAsc();
        for (PartialPayment p : payments) {
            sb.append(formatPartialPaymentInsert(p)).append("\n");
        }
        sb.append("\n");

        sb.append("-- 4. APP USERS\n");
        try {
            List<?> users = restClient.get().uri("/api/auth/users").retrieve().body(List.class);
            if (users != null) {
                for (Object obj : users) {
                    if (obj instanceof Map<?, ?> u) {
                        sb.append(String.format(
                                "INSERT INTO swarna_khata.app_users (user_id, username, password, full_name, role, can_hard_delete) VALUES (%s, '%s', 'CHANGE_ME', '%s', '%s', %s) ON CONFLICT (username) DO NOTHING;\n",
                                u.get("userId"),
                                escapeSql(strOrNull(u.get("username"))),
                                escapeSql(strOrNull(u.get("fullName"))),
                                escapeSql(strOrNull(u.get("role"))),
                                Boolean.TRUE.equals(u.get("canHardDelete")) ? "TRUE" : "FALSE"
                        ));
                    }
                }
            }
        } catch (Exception e) {
            sb.append("-- Warning: Could not fetch users from auth service: ")
                    .append(String.valueOf(e.getMessage()).replaceAll("[\\r\\n]+", " "))
                    .append("\n");
        }
        sb.append("\n");

        sb.append("-- 5. AUDIT LOGS\n");
        List<AuditLog> logs = auditLogRepository.findAll();
        for (AuditLog a : logs) {
            sb.append(String.format(
                    "INSERT INTO swarna_khata.audit_logs (audit_id, action_type, entity_type, entity_id, performed_by, details, performed_at) VALUES (%d, '%s', '%s', %s, '%s', %s, %s) ON CONFLICT (audit_id) DO NOTHING;\n",
                    a.getAuditId(),
                    escapeSql(a.getActionType()),
                    escapeSql(a.getEntityType()),
                    a.getEntityId() != null ? a.getEntityId() : "NULL",
                    escapeSql(a.getPerformedBy()),
                    sqlStrOrNull(a.getDetails()),
                    sqlStrOrNull(a.getPerformedAt())
            ));
        }

        sb.append("\n-- 6. Continue ID numbering after the restored rows\n");
        for (String[] t : new String[][]{{"customers", "customer_id"}, {"gold_loans", "loan_id"},
                {"partial_payments", "payment_id"}, {"app_users", "user_id"}, {"audit_logs", "audit_id"}}) {
            sb.append(String.format(
                    "SELECT setval(pg_get_serial_sequence('swarna_khata.%s', '%s'), COALESCE((SELECT MAX(%s) FROM swarna_khata.%s), 0) + 1, false);\n",
                    t[0], t[1], t[1], t[0]));
        }

        String filename = "swarna_khata_FULL_backup_" + LocalDate.now() + ".sql";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + filename)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/backup/sql/daily")
    public ResponseEntity<byte[]> downloadDailySqlBackup(
            @RequestParam(value = "date", required = false) LocalDate date
    ) {
        LocalDate targetDate = (date != null) ? date : LocalDate.now();
        StringBuilder sb = new StringBuilder();
        sb.append("-- =====================================================================\n");
        sb.append("-- Swarna Khata DAILY SQL Backup for Date: ")
                .append(targetDate.format(DISPLAY_DATE_FORMAT))
                .append(" (")
                .append(targetDate)
                .append(")\n");
        sb.append("-- Generated at: ").append(LocalDateTime.now()).append("\n");
        sb.append("-- =====================================================================\n\n");

        // Pledged, returned, entered or changed on that day (includes back-dated entries)
        List<GoldLoan> dailyLoans = repository.findAll().stream()
                .filter(l -> targetDate.equals(l.getMoneyGivenDate()) || targetDate.equals(l.getGoldTakingBackDate())
                        || (l.getCreatedAt() != null && targetDate.equals(l.getCreatedAt().toLocalDate()))
                        || (l.getUpdatedAt() != null && targetDate.equals(l.getUpdatedAt().toLocalDate())))
                .toList();
        Set<Long> custIds = new LinkedHashSet<>();
        for (GoldLoan l : dailyLoans) {
            custIds.add(l.getCustomerId());
        }

        sb.append("-- 1. CUSTOMERS INVOLVED TODAY\n");
        for (Long cid : custIds) {
            try {
                Map<?, ?> c = restClient.get().uri("/api/customers/{id}", cid).retrieve().body(Map.class);
                if (c != null) {
                    sb.append(String.format(
                            "INSERT INTO swarna_khata.customers (customer_id, name, age, village_or_city, phone_number, referral_name, default_interest_rate_monthly, id_proof_type, id_proof_file_path, aadhaar_number, referral_aadhaar_number) VALUES (%s, '%s', %s, %s, %s, %s, %s, %s, %s, %s, %s) ON CONFLICT (customer_id) DO NOTHING;\n",
                            c.get("customerId"),
                            escapeSql(strOrNull(c.get("name"))),
                            c.get("age") != null ? c.get("age") : "NULL",
                            sqlStrOrNull(c.get("villageOrCity")),
                            sqlStrOrNull(c.get("phoneNumber")),
                            sqlStrOrNull(c.get("referralName")),
                            c.get("defaultInterestRateMonthly") != null ? c.get("defaultInterestRateMonthly") : "2.00",
                            sqlStrOrNull(c.get("idProofType")),
                            sqlStrOrNull(c.get("idProofFilePath")),
                            sqlStrOrNull(c.get("aadhaarNumber")),
                            sqlStrOrNull(c.get("referralAadhaarNumber"))
                    ));
                }
            } catch (Exception e) {
                sb.append("-- Warning: Could not fetch customer ").append(cid).append(" from KYC service\n");
            }
        }
        sb.append("\n");

        sb.append("-- 2. GOLD LOANS PLEDGED OR RETURNED ON ").append(targetDate).append("\n");
        if (dailyLoans.isEmpty()) {
            sb.append("-- No gold loans pledged or returned on ").append(targetDate).append(".\n");
        } else {
            for (GoldLoan l : dailyLoans) {
                sb.append(formatGoldLoanInsert(l)).append("\n");
            }
        }
        sb.append("\n");

        sb.append("-- 3. PARTIAL PAYMENTS RECORDED ON ").append(targetDate).append("\n");
        List<PartialPayment> dailyPayments = paymentRepository.findByPaymentDateOrderByPaymentIdAsc(targetDate);
        if (dailyPayments.isEmpty()) {
            sb.append("-- No partial payments recorded on ").append(targetDate).append(".\n");
        } else {
            for (PartialPayment p : dailyPayments) {
                sb.append(formatPartialPaymentInsert(p)).append("\n");
            }
        }

        String filename = "swarna_khata_DAILY_backup_" + targetDate + ".sql";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + filename)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private String formatGoldLoanInsert(GoldLoan l) {
        return String.format(
                "INSERT INTO swarna_khata.gold_loans (loan_id, customer_id, gold_description, gold_image_file_path, gold_weight_grams, gold_rate_per_gram, half_weight_valuation, principal_amount, money_given_by, interest_rate_monthly, interest_type, money_given_date, gold_taking_back_date, settled_amount, status, approval_status, reviewed_by, storage_box_or_bag, diary_page_number, created_by, updated_by, reviewed_at, created_at, updated_at) VALUES (%d, %d, %s, %s, %s, %s, %s, %s, %s, %s, '%s', '%s', %s, %s, '%s', '%s', %s, %s, %s, %s, %s, %s, %s, %s) ON CONFLICT (loan_id) DO UPDATE SET gold_taking_back_date = EXCLUDED.gold_taking_back_date, settled_amount = EXCLUDED.settled_amount, status = EXCLUDED.status, approval_status = EXCLUDED.approval_status, reviewed_by = EXCLUDED.reviewed_by, storage_box_or_bag = EXCLUDED.storage_box_or_bag, diary_page_number = EXCLUDED.diary_page_number, updated_by = EXCLUDED.updated_by;",
                l.getLoanId(),
                l.getCustomerId(),
                sqlStrOrNull(l.getGoldDescription()),
                sqlStrOrNull(l.getGoldImageFilePath()),
                l.getGoldWeightGrams(),
                l.getGoldRatePerGram(),
                l.getHalfWeightValuation(),
                l.getPrincipalAmount(),
                sqlStrOrNull(l.getMoneyGivenBy()),
                l.getInterestRateMonthly(),
                escapeSql(l.getInterestType()),
                l.getMoneyGivenDate(),
                l.getGoldTakingBackDate() != null ? "'" + l.getGoldTakingBackDate() + "'" : "NULL",
                l.getSettledAmount() != null ? l.getSettledAmount().toPlainString() : "NULL",
                escapeSql(l.getStatus()),
                escapeSql(l.getApprovalStatus() != null ? l.getApprovalStatus() : "APPROVED"),
                sqlStrOrNull(l.getReviewedBy()),
                sqlStrOrNull(l.getStorageBoxOrBag()),
                sqlStrOrNull(l.getDiaryPageNumber()),
                sqlStrOrNull(l.getCreatedBy()),
                sqlStrOrNull(l.getUpdatedBy()),
                sqlStrOrNull(l.getReviewedAt()),
                sqlStrOrNull(l.getCreatedAt()),
                sqlStrOrNull(l.getUpdatedAt())
        );
    }

    private String formatPartialPaymentInsert(PartialPayment p) {
        return String.format(
                "INSERT INTO swarna_khata.partial_payments (payment_id, loan_id, paid_amount, payment_date, notes) VALUES (%d, %d, %s, '%s', %s) ON CONFLICT (payment_id) DO NOTHING;",
                p.getPaymentId(),
                p.getLoanId(),
                p.getPaidAmount(),
                p.getPaymentDate(),
                sqlStrOrNull(p.getNotes())
        );
    }

    private String strOrNull(Object obj) {
        return obj == null ? "" : String.valueOf(obj);
    }

    private String sqlStrOrNull(Object obj) {
        if (obj == null) {
            return "NULL";
        }
        String s = String.valueOf(obj);
        if (s.isBlank()) {
            return "NULL";
        }
        return "'" + escapeSql(s) + "'";
    }

    private String escapeSql(String s) {
        return s == null ? "" : s.replace("'", "''");
    }

    @GetMapping
    @Cacheable(value = "allLoans", key = "#root.target.viewerRole()")
    public ResponseEntity<Map<String, Object>> getAllLoans() {
        List<GoldLoan> loans = repository.findAllByOrderByMoneyGivenDateDescLoanIdDesc();
        return ResponseEntity.ok(buildSummaryResponse("ALL", loans));
    }

    @GetMapping("/year/{year}")
    @Cacheable(value = "loansByYear", key = "#root.target.viewerRole() + #year")
    public ResponseEntity<Map<String, Object>> getLoansByYear(@PathVariable int year) {
        LocalDate start = LocalDate.of(year, 1, 1);
        LocalDate end = LocalDate.of(year, 12, 31);
        List<GoldLoan> loans = repository.findByGivenDateRange(start, end);
        return ResponseEntity.ok(buildSummaryResponse(String.valueOf(year), loans));
    }

    @GetMapping("/day/{date}")
    @Cacheable(value = "loansByDay", key = "#root.target.viewerRole() + #date")
    public ResponseEntity<Map<String, Object>> getLoansByDay(@PathVariable LocalDate date) {
        List<GoldLoan> loans = repository.findByMoneyGivenDateOrderByCreatedAtDescLoanIdDesc(date);
        return ResponseEntity.ok(buildSummaryResponse("DAY_" + date, loans));
    }

    @GetMapping("/created-day/{date}")
    @Cacheable(value = "loansCreatedByDay", key = "#root.target.viewerRole() + #date")
    public ResponseEntity<Map<String, Object>> getLoansCreatedOnDay(@PathVariable LocalDate date) {
        LocalDateTime startOfDay = date.atStartOfDay();
        LocalDateTime endOfNextDay = date.plusDays(1).atStartOfDay();
        List<GoldLoan> loans = repository.findByCreatedAtRange(startOfDay, endOfNextDay);
        return ResponseEntity.ok(buildSummaryResponse("CREATED_" + date, loans));
    }

    @GetMapping("/created-range")
    @Cacheable(value = "loansCreatedByDay", key = "#root.target.viewerRole() + #from + '_' + #to")
    public ResponseEntity<?> getLoansCreatedInRange(@RequestParam("from") LocalDate from, @RequestParam("to") LocalDate to) {
        if (to.isBefore(from)) {
            return ResponseEntity.badRequest().body("The 'to' date cannot be before the 'from' date.");
        }
        List<GoldLoan> loans = repository.findByCreatedAtRange(from.atStartOfDay(), to.plusDays(1).atStartOfDay());
        return ResponseEntity.ok(buildSummaryResponse("CREATED_" + from + "_" + to, loans));
    }

    @GetMapping("/export/excel")
    public ResponseEntity<byte[]> exportExcel(@RequestParam(value = "year", required = false) Integer year,
                                              @RequestParam(value = "date", required = false) LocalDate date,
                                              @RequestParam(value = "createdDate", required = false) LocalDate createdDate) throws IOException {
        List<GoldLoan> found;
        if (date != null) {
            found = repository.findByMoneyGivenDateOrderByCreatedAtDescLoanIdDesc(date);
        } else if (createdDate != null) {
            found = repository.findByCreatedAtRange(createdDate.atStartOfDay(), createdDate.plusDays(1).atStartOfDay());
        } else if (year != null) {
            found = repository.findByGivenDateRange(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
        } else {
            found = repository.findAllByOrderByMoneyGivenDateDescLoanIdDesc();
        }
        List<GoldLoan> loans = visibleLoans(found);
        Map<Long, Map<?, ?>> customers = fetchCustomersById();
        boolean admin = "ADMIN".equals(viewerRole());

        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet(year != null ? "Loans_" + year : "All_Gold_Loans");

            CellStyle headerStyle = workbook.createCellStyle();
            Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);

            String[] columns = {
                    "Loan ID", "Customer ID", "Customer Name", "Age", "Village / City",
                    "Referral Name", "Phone", "ID Proof Type", "Gold Description", "Gold Weight (g)",
                    "Half-Weight Valuation (₹)", "Principal Given (₹)", "Money Given By",
                    "Interest Type", "Interest Rate (₹/mo)", "Money Given Date", "Gold Taking Back Date",
                    "Item Status", "Duration", "Current Interest (₹)", "Partial Paid (₹)", "Net Payable (₹)",
                    "Settled Amount (₹)", "Diary Page No.", "Review Status", "Box / Bag Location", "Created By", "Updated By"
            };

            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < columns.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(columns[i]);
                cell.setCellStyle(headerStyle);
            }

            int rowIdx = 1;
            for (GoldLoan loan : loans) {
                Map<String, Object> r = enrichLoanWithInterest(loan);
                Map<?, ?> cust = customers.getOrDefault(loan.getCustomerId(), Collections.emptyMap());

                boolean isItemActive = loan.getGoldTakingBackDate() == null && !"CLOSED".equalsIgnoreCase(loan.getStatus());
                String givenDateFormatted = loan.getMoneyGivenDate() != null
                        ? loan.getMoneyGivenDate().format(DISPLAY_DATE_FORMAT)
                        : "";
                String returnDateFormatted = loan.getGoldTakingBackDate() != null
                        ? loan.getGoldTakingBackDate().format(DISPLAY_DATE_FORMAT)
                        : "Not Returned";

                Row row = sheet.createRow(rowIdx++);
                row.createCell(0).setCellValue(String.valueOf(r.get("loanId")));
                row.createCell(1).setCellValue(String.valueOf(r.get("customerId")));
                row.createCell(2).setCellValue(cust.get("name") != null ? String.valueOf(cust.get("name")) : "Unknown");
                row.createCell(3).setCellValue(cust.get("age") != null ? String.valueOf(cust.get("age")) : "");
                row.createCell(4).setCellValue(cust.get("villageOrCity") != null ? String.valueOf(cust.get("villageOrCity")) : "");
                row.createCell(5).setCellValue(cust.get("referralName") != null ? String.valueOf(cust.get("referralName")) : "");
                row.createCell(6).setCellValue(cust.get("phoneNumber") != null ? String.valueOf(cust.get("phoneNumber")) : "");
                row.createCell(7).setCellValue(cust.get("idProofType") != null ? String.valueOf(cust.get("idProofType")) : "");
                row.createCell(8).setCellValue(r.get("goldDescription") != null ? String.valueOf(r.get("goldDescription")) : "");
                row.createCell(9).setCellValue(Double.parseDouble(String.valueOf(r.get("goldWeightGrams"))));
                row.createCell(10).setCellValue(Double.parseDouble(String.valueOf(r.get("halfWeightValuation"))));
                row.createCell(11).setCellValue(Double.parseDouble(String.valueOf(r.get("principalAmount"))));
                row.createCell(12).setCellValue(r.get("moneyGivenBy") != null ? String.valueOf(r.get("moneyGivenBy")) : "");
                row.createCell(13).setCellValue(String.valueOf(r.get("interestType")));
                row.createCell(14).setCellValue(Double.parseDouble(String.valueOf(r.get("interestRateMonthly"))));
                row.createCell(15).setCellValue(givenDateFormatted);
                row.createCell(16).setCellValue(returnDateFormatted);
                row.createCell(17).setCellValue(isItemActive ? "Active" : "Not Active");
                row.createCell(18).setCellValue(String.valueOf(r.get("durationText")));
                row.createCell(19).setCellValue(Double.parseDouble(String.valueOf(r.get("calculatedInterest"))));
                row.createCell(20).setCellValue(Double.parseDouble(String.valueOf(r.get("partialPaidTotal"))));
                row.createCell(21).setCellValue(Double.parseDouble(String.valueOf(r.get("netPayable"))));
                if (loan.getSettledAmount() != null) {
                    row.createCell(22).setCellValue(loan.getSettledAmount().doubleValue());
                }
                row.createCell(23).setCellValue(r.get("diaryPageNumber") != null ? String.valueOf(r.get("diaryPageNumber")) : "");
                row.createCell(24).setCellValue(r.get("approvalStatus") != null ? String.valueOf(r.get("approvalStatus")) : "APPROVED");
                row.createCell(25).setCellValue(admin && r.get("storageBoxOrBag") != null ? String.valueOf(r.get("storageBoxOrBag")) : "");
                row.createCell(26).setCellValue(r.get("createdBy") != null ? String.valueOf(r.get("createdBy")) : "");
                row.createCell(27).setCellValue(r.get("updatedBy") != null ? String.valueOf(r.get("updatedBy")) : "");
            }

            for (int i = 0; i < columns.length; i++) {
                sheet.autoSizeColumn(i);
            }

            workbook.write(out);
            String filename = (year != null) ? "swarna_khata_" + year + ".xlsx" : "swarna_khata_all.xlsx";

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + filename)
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(out.toByteArray());
        }
    }

    /** Finds a gold photo from the path saved in the database, even if the service was started from another folder. */
    private Path resolveGoldImage(String stored) {
        if (stored == null || stored.isBlank()) return null;
        String cleaned = stored.trim().replace('\\', '/');
        String fileName = cleaned.substring(cleaned.lastIndexOf('/') + 1);
        if (fileName.isBlank()) return null;
        List<Path> candidates = List.of(
                Paths.get(cleaned).toAbsolutePath().normalize(),
                Paths.get(goldUploadDir).toAbsolutePath().normalize().resolve(fileName),
                Paths.get("gold-loan-service/uploads/gold_images").toAbsolutePath().normalize().resolve(fileName),
                Paths.get("../gold-loan-service/uploads/gold_images").toAbsolutePath().normalize().resolve(fileName));
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate) && Files.isReadable(candidate)) return candidate;
        }
        return null;
    }

    private Path saveGoldImage(Long customerId, MultipartFile goldImageFile) throws IOException {
        Path uploadPath = Paths.get(goldUploadDir).toAbsolutePath().normalize();
        if (!Files.exists(uploadPath)) {
            Files.createDirectories(uploadPath);
        }
        // The original name comes from the client, so strip path separators and other unsafe characters.
        String originalName = Objects.requireNonNullElse(goldImageFile.getOriginalFilename(), "image")
                .replaceAll("[^A-Za-z0-9._-]", "_");
        String fileName = "gold_cust" + customerId + "_" + System.currentTimeMillis() + "_" + originalName;
        Path filePath = uploadPath.resolve(fileName);
        Files.copy(goldImageFile.getInputStream(), filePath, StandardCopyOption.REPLACE_EXISTING);
        return filePath;
    }

    private Map<String, Object> buildSummaryResponse(String filterLabel, List<GoldLoan> loans) {
        loans = visibleLoans(loans);
        Map<Long, Map<?, ?>> customerByIdMap = fetchCustomersById();

        // Batch load partial payments for all loans in a single IN query to eliminate N+1 DB queries
        Map<Long, BigDecimal> partialPaidByLoanId = new HashMap<>();
        if (!loans.isEmpty()) {
            List<Long> loanIds = loans.stream().map(GoldLoan::getLoanId).toList();
            for (PartialPayment p : paymentRepository.findByLoanIdIn(loanIds)) {
                partialPaidByLoanId.merge(p.getLoanId(), p.getPaidAmount(), BigDecimal::add);
            }
        }

        List<Map<String, Object>> enrichedList = new ArrayList<>(loans.size());
        BigDecimal totalPrincipal = BigDecimal.ZERO;
        BigDecimal totalInterest = BigDecimal.ZERO;
        LocalDateTime latestCreatedAt = null;

        for (GoldLoan loan : loans) {
            BigDecimal partialPaid = partialPaidByLoanId.getOrDefault(loan.getLoanId(), BigDecimal.ZERO)
                    .setScale(2, RoundingMode.HALF_UP);
            Map<String, Object> record = enrichLoanWithInterestBatch(loan, partialPaid);

            Map<?, ?> customer = customerByIdMap.get(loan.getCustomerId());
            if (customer == null) {
                try {
                    customer = restClient.get()
                            .uri("/api/customers/{id}", loan.getCustomerId())
                            .retrieve()
                            .body(Map.class);
                } catch (Exception e) {
                    customer = Collections.singletonMap("name", "Customer #" + loan.getCustomerId());
                }
            }
            if (!"ADMIN".equals(viewerRole())) {
                record.put("storageBoxOrBag", null);
            }
            record.put("customer", customer);
            enrichedList.add(record);

            totalPrincipal = totalPrincipal.add(loan.getPrincipalAmount());
            totalInterest = totalInterest.add((BigDecimal) record.get("calculatedInterest"));

            LocalDateTime effectiveCreated = loan.getCreatedAt() != null
                    ? loan.getCreatedAt()
                    : (loan.getMoneyGivenDate() != null ? loan.getMoneyGivenDate().atStartOfDay() : null);
            if (effectiveCreated != null && (latestCreatedAt == null || effectiveCreated.isAfter(latestCreatedAt))) {
                latestCreatedAt = effectiveCreated;
            }
        }

        DateTimeFormatter tsFormatter = DateTimeFormatter.ofPattern("dd - MMM - yyyy hh:mm a", Locale.ENGLISH);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("filter", filterLabel != null ? filterLabel : "ALL");
        response.put("totalLoans", enrichedList.size());
        response.put("lastCreatedDate", latestCreatedAt != null ? latestCreatedAt.format(tsFormatter) : "-");
        response.put("totalPrincipalGiven", totalPrincipal);
        response.put("totalInterestAccrued", totalInterest);
        response.put("records", enrichedList);
        return response;
    }

    /** For a single loan: looks up its partial payments, then calculates interest. */
    private Map<String, Object> enrichLoanWithInterest(GoldLoan loan) {
        List<PartialPayment> payments = paymentRepository.findByLoanIdOrderByPaymentDateAsc(loan.getLoanId());
        BigDecimal partialPaidTotal = payments.stream()
                .map(PartialPayment::getPaidAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);

        return enrichLoanWithInterestBatch(loan, partialPaidTotal);
    }

    private Map<String, Object> enrichLoanWithInterestBatch(GoldLoan loan, BigDecimal partialPaidTotal) {
        InterestCalculator.Result calc = InterestCalculator.calculate(loan, LocalDate.now());
        long daysElapsed = calc.daysElapsed();
        String durationText = calc.durationText();
        BigDecimal interest = calc.interest();

        BigDecimal grossPayable = loan.getPrincipalAmount().add(interest);
        BigDecimal netPayable = grossPayable.subtract(partialPaidTotal).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("loanId", loan.getLoanId());
        map.put("customerId", loan.getCustomerId());
        map.put("goldDescription", loan.getGoldDescription());
        map.put("hasGoldImage", loan.getGoldImageFilePath() != null && !loan.getGoldImageFilePath().isBlank());
        map.put("goldWeightGrams", loan.getGoldWeightGrams());
        map.put("halfWeightValuation", loan.getHalfWeightValuation());
        map.put("principalAmount", loan.getPrincipalAmount());
        map.put("moneyGivenBy", loan.getMoneyGivenBy());
        map.put("interestRateMonthly", loan.getInterestRateMonthly());
        map.put("interestType", loan.getInterestType());
        map.put("moneyGivenDate", loan.getMoneyGivenDate());
        map.put("moneyGivenDateFormatted", loan.getMoneyGivenDate() != null ? loan.getMoneyGivenDate().format(DISPLAY_DATE_FORMAT) : "-");
        map.put("goldTakingBackDate", loan.getGoldTakingBackDate());
        map.put("goldTakingBackDateFormatted", loan.getGoldTakingBackDate() != null ? loan.getGoldTakingBackDate().format(DISPLAY_DATE_FORMAT) : "-");
        map.put("settledAmount", loan.getSettledAmount());
        map.put("status", loan.getStatus());
        map.put("itemActive", loan.getGoldTakingBackDate() == null && !"CLOSED".equalsIgnoreCase(loan.getStatus()));
        map.put("daysElapsed", daysElapsed);
        map.put("durationText", durationText);
        map.put("calculatedInterest", interest);
        map.put("partialPaidTotal", partialPaidTotal);
        map.put("totalPayable", grossPayable);
        map.put("netPayable", netPayable);
        map.put("approvalStatus", loan.getApprovalStatus() != null ? loan.getApprovalStatus() : "APPROVED");
        map.put("reviewedBy", loan.getReviewedBy());
        map.put("storageBoxOrBag", loan.getStorageBoxOrBag());
        map.put("diaryPageNumber", loan.getDiaryPageNumber());
        DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("dd - MMM - yyyy hh:mm a", Locale.ENGLISH);
        LocalDateTime createdTs = loan.getCreatedAt() != null
                ? loan.getCreatedAt()
                : (loan.getMoneyGivenDate() != null ? loan.getMoneyGivenDate().atStartOfDay() : null);
        map.put("createdAt", createdTs);
        map.put("createdAtFormatted", createdTs != null ? createdTs.format(tsFmt) : "-");
        map.put("createdBy", loan.getCreatedBy());
        map.put("updatedBy", loan.getUpdatedBy());
        return map;
    }
}