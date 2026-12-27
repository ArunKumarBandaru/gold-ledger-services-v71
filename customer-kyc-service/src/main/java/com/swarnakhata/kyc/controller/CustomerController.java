package com.swarnakhata.kyc.controller;

import com.swarnakhata.kyc.entity.AppUser;
import com.swarnakhata.kyc.entity.Customer;
import com.swarnakhata.kyc.repository.AppUserRepository;
import com.swarnakhata.kyc.repository.CustomerRepository;
import com.swarnakhata.kyc.service.OwnerNotifier;
import com.swarnakhata.kyc.service.OwnerNotifier.Mail;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.Collections;
import java.util.List;

@RestController
@RequestMapping("/api/customers")
public class CustomerController {

    private final CustomerRepository repository;
    private final AppUserRepository userRepository;

    @Value("${file.upload-dir}")
    private String uploadDir;

    private final OwnerNotifier ownerNotifier;

    public CustomerController(CustomerRepository repository, AppUserRepository userRepository, OwnerNotifier ownerNotifier) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.ownerNotifier = ownerNotifier;
    }

    private boolean isAdminUser(String username) {
        if (username == null || username.isBlank()) return false;
        return userRepository.findByUsernameIgnoreCase(username.trim())
                .map(u -> "ADMIN".equalsIgnoreCase(u.getRole()))
                .orElse(false);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @CacheEvict(value = {"allCustomers", "customerById", "customerSearch"}, allEntries = true)
    public ResponseEntity<?> registerCustomer(
            @RequestParam("name") String name,
            @RequestParam(value = "age", required = false) Integer age,
            @RequestParam(value = "villageOrCity", required = false) String villageOrCity,
            @RequestParam(value = "referralName", required = false) String referralName,
            @RequestParam(value = "phoneNumber", required = false) String phoneNumber,
            @RequestParam(value = "defaultInterestRateMonthly", defaultValue = "2.00") BigDecimal defaultInterestRateMonthly,
            @RequestParam(value = "idProofType", required = false) String idProofType,
            @RequestParam(value = "aadhaarNumber", required = false) String aadhaarNumber,
            @RequestParam(value = "referralAadhaarNumber", required = false) String referralAadhaarNumber,
            @RequestParam(value = "performedBy", defaultValue = "") String performedBy,
            @RequestParam(value = "notify", defaultValue = "true") boolean notify,
            @RequestParam(value = "idProofFile", required = false) MultipartFile idProofFile
    ) throws IOException {
        name = cleanName(name);
        if (name.isEmpty()) {
            return ResponseEntity.badRequest().body("Customer name is required.");
        }
        String aad = digitsOrNull(aadhaarNumber), refAad = digitsOrNull(referralAadhaarNumber);
        if ((aad != null && !aad.matches("\\d{12}")) || (refAad != null && !refAad.matches("\\d{12}"))) {
            return ResponseEntity.badRequest().body("Aadhaar number must be exactly 12 digits (or leave it empty).");
        }
        Customer same = findOtherWithName(name, null);
        if (same != null) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(duplicateMessage(same));
        }
        Customer customer = new Customer();
        customer.setName(name);
        customer.setAge(age);
        customer.setVillageOrCity(villageOrCity != null && !villageOrCity.isBlank() ? villageOrCity.trim() : null);
        customer.setReferralName(referralName != null && !referralName.isBlank() ? referralName.trim() : null);
        customer.setPhoneNumber(phoneNumber != null && !phoneNumber.isBlank() ? phoneNumber.trim() : null);
        customer.setDefaultInterestRateMonthly(defaultInterestRateMonthly);
        customer.setIdProofType(idProofType != null && !idProofType.isBlank() ? idProofType.trim().toUpperCase() : null);
        customer.setAadhaarNumber(aad);
        customer.setReferralAadhaarNumber(refAad);
        if (idProofFile != null && !idProofFile.isEmpty()) {          // the ID photo is optional
            customer.setIdProofFilePath(saveUploadedFile(name, idProofFile).toString());
        }

        try {
            Customer saved = repository.save(customer);
            if (notify) ownerNotifier.notifyOwner("New customer added: " + saved.getName() + " (Customer #" + saved.getCustomerId() + ")",
                    Mail.intro("A new customer was added.")
                            .table("Summary", "Added by", performedBy.isBlank() ? "-" : performedBy)
                            .table("Customer", "Name", saved.getName(), "Customer #", String.valueOf(saved.getCustomerId()),
                                    "Village / City", orDash(saved.getVillageOrCity()), "Phone", orDash(saved.getPhoneNumber()),
                                    "Referred by", orDash(saved.getReferralName()),
                                    "Default interest (per Rs 100 per month)", String.valueOf(saved.getDefaultInterestRateMonthly())));
            return ResponseEntity.ok(saved);
        } catch (DataIntegrityViolationException e) {   // two people saved the same name at the same moment
            Customer other = findOtherWithName(name, null);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(other != null ? duplicateMessage(other) : "A customer with this name already exists.");
        }
    }

    @PutMapping(value = "/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @CacheEvict(value = {"allCustomers", "customerById", "customerSearch"}, allEntries = true)
    public ResponseEntity<?> updateCustomer(
            @PathVariable Long id,
            @RequestParam("name") String name,
            @RequestParam(value = "age", required = false) Integer age,
            @RequestParam(value = "villageOrCity", required = false) String villageOrCity,
            @RequestParam(value = "referralName", required = false) String referralName,
            @RequestParam(value = "phoneNumber", required = false) String phoneNumber,
            @RequestParam("defaultInterestRateMonthly") BigDecimal defaultInterestRateMonthly,
            @RequestParam(value = "idProofType", required = false) String idProofType,
            @RequestParam(value = "aadhaarNumber", required = false) String aadhaarNumber,
            @RequestParam(value = "referralAadhaarNumber", required = false) String referralAadhaarNumber,
            @RequestParam(value = "performedBy", defaultValue = "") String performedBy,
            @RequestParam(value = "changeReason", required = false) String changeReason,
            @RequestParam(value = "notify", defaultValue = "true") boolean notify,
            @RequestParam(value = "idProofFile", required = false) MultipartFile idProofFile
    ) throws IOException {
        if (!isAdminUser(performedBy)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body("Permission denied: Updating customer records is restricted to ADMIN users.");
        }
        Customer customer = repository.findById(id).orElse(null);
        if (customer == null) return ResponseEntity.notFound().build();

        name = cleanName(name);
        if (name.isEmpty()) {
            return ResponseEntity.badRequest().body("Customer name is required.");
        }
        String aad = digitsOrNull(aadhaarNumber), refAad = digitsOrNull(referralAadhaarNumber);
        if ((aad != null && !aad.matches("\\d{12}")) || (refAad != null && !refAad.matches("\\d{12}"))) {
            return ResponseEntity.badRequest().body("Aadhaar number must be exactly 12 digits (or leave it empty).");
        }
        // names are unique: only look when the name is actually being changed
        if (!name.equalsIgnoreCase(cleanName(customer.getName()))) {
            Customer same = findOtherWithName(name, id);
            if (same != null) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(duplicateMessage(same));
            }
        }

        // What is being changed (old -> new). Money-related records: every change needs a purpose.
        String newVillage = villageOrCity != null && !villageOrCity.isBlank() ? villageOrCity.trim() : null;
        String newReferral = referralName != null && !referralName.isBlank() ? referralName.trim() : null;
        String newPhone = phoneNumber != null && !phoneNumber.isBlank() ? phoneNumber.trim() : null;
        String newIdType = idProofType != null && !idProofType.isBlank() ? idProofType.trim().toUpperCase() : null;
        java.util.List<String> changes = new java.util.ArrayList<>();
        diff(changes, "Name", customer.getName(), name);
        diff(changes, "Age", customer.getAge(), age);
        diff(changes, "Village/City", customer.getVillageOrCity(), newVillage);
        diff(changes, "Referral", customer.getReferralName(), newReferral);
        diff(changes, "Phone", customer.getPhoneNumber(), newPhone);
        if (customer.getDefaultInterestRateMonthly() == null || defaultInterestRateMonthly == null
                || customer.getDefaultInterestRateMonthly().compareTo(defaultInterestRateMonthly) != 0) {
            changes.add("Default interest: " + customer.getDefaultInterestRateMonthly() + " -> " + defaultInterestRateMonthly);
        }
        diff(changes, "ID proof type", customer.getIdProofType(), newIdType);
        if (!java.util.Objects.equals(customer.getAadhaarNumber(), aad)) changes.add("Aadhaar number changed");
        if (!java.util.Objects.equals(customer.getReferralAadhaarNumber(), refAad)) changes.add("Referral Aadhaar changed");
        if (idProofFile != null && !idProofFile.isEmpty()) changes.add("ID proof photo replaced");
        String reason = changeReason == null ? "" : changeReason.trim();
        if (!changes.isEmpty() && reason.length() < 3) {
            return ResponseEntity.badRequest().body("Give a reason (purpose) for changing the customer details.");
        }

        customer.setName(name);
        customer.setAge(age);
        customer.setVillageOrCity(newVillage);
        customer.setReferralName(newReferral);
        customer.setPhoneNumber(newPhone);
        customer.setDefaultInterestRateMonthly(defaultInterestRateMonthly);
        customer.setIdProofType(newIdType);
        customer.setAadhaarNumber(aad);
        customer.setReferralAadhaarNumber(refAad);

        if (idProofFile != null && !idProofFile.isEmpty()) {
            Path filePath = saveUploadedFile(name, idProofFile);
            customer.setIdProofFilePath(filePath.toString());
        }

        try {
            Customer saved = repository.save(customer);
            if (notify && !changes.isEmpty()) {
                ownerNotifier.notifyOwner("Customer edited: " + saved.getName() + " (Customer #" + saved.getCustomerId() + ")",
                        Mail.intro("Customer details were edited.")
                                .table("Summary", "Edited by", performedBy, "Reason", reason)
                                .changes("What changed", changes)
                                .table("Customer now", "Name", saved.getName(), "Customer #", String.valueOf(saved.getCustomerId()),
                                        "Village / City", orDash(saved.getVillageOrCity()), "Phone", orDash(saved.getPhoneNumber()),
                                        "Referred by", orDash(saved.getReferralName())));
            }
            return ResponseEntity.ok(saved);
        } catch (DataIntegrityViolationException e) {
            Customer other = findOtherWithName(name, id);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(other != null ? duplicateMessage(other) : "A customer with this name already exists.");
        }
    }

    private static String orDash(String v) {
        return v == null || v.isBlank() ? "-" : v;
    }

    private static void diff(java.util.List<String> out, String label, Object before, Object after) {
        String b = before == null ? "" : String.valueOf(before).trim(), a = after == null ? "" : String.valueOf(after).trim();
        if (!b.equals(a)) out.add(label + ": '" + b + "' -> '" + a + "'");
    }

    /** Spaces/hyphens removed; empty becomes null. */
    private static String digitsOrNull(String raw) {
        if (raw == null) return null;
        String d = raw.replaceAll("[\\s-]", "");
        return d.isEmpty() ? null : d;
    }

    /** Trims the name and squeezes repeated spaces, so "Ravi  Kumar " and "ravi kumar" count as the same name. */
    private static String cleanName(String name) {
        return name == null ? "" : name.trim().replaceAll("\\s+", " ");
    }

    private Customer findOtherWithName(String cleanedName, Long ignoreId) {
        for (Customer c : repository.findByNameIgnoreCase(cleanedName)) {
            if (ignoreId == null || !ignoreId.equals(c.getCustomerId())) return c;
        }
        return null;
    }

    private static String duplicateMessage(Customer c) {
        return "A customer named '" + c.getName() + "' already exists (Customer #" + c.getCustomerId()
                + "). Customer names are unique: use Select Existing Customer to add items to that customer.";
    }

    @GetMapping
    @Cacheable("allCustomers")
    public List<Customer> getAllCustomers() {
        return repository.findAllByOrderByCustomerIdDesc();
    }

    @GetMapping("/search")
    @Cacheable(value = "customerSearch", key = "(#customerId != null ? #customerId : 'ALL') + '_' + (#name != null ? #name.trim().toLowerCase() : 'ALL')")
    public List<Customer> searchCustomers(
            @RequestParam(value = "customerId", required = false) Long customerId,
            @RequestParam(value = "name", required = false) String name
    ) {
        if (customerId != null) {
            return repository.findById(customerId)
                    .map(Collections::singletonList)
                    .orElse(Collections.emptyList());
        }
        if (name != null && !name.isBlank()) {
            return repository.findByNameContainingIgnoreCaseOrderByCustomerIdDesc(name.trim());
        }
        return repository.findAllByOrderByCustomerIdDesc();
    }

    /** Customers saved with this Aadhaar number (12 digits). Only a hint for the entry screen: it never blocks saving. */
    @GetMapping("/by-aadhaar/{aadhaar}")
    public List<Customer> byAadhaar(@PathVariable String aadhaar) {
        String d = digitsOrNull(aadhaar);
        if (d == null || !d.matches("\\d{12}")) return Collections.emptyList();
        return repository.findByAadhaarNumberOrderByCustomerIdDesc(d);
    }

    @GetMapping("/{id}")
    @Cacheable(value = "customerById", key = "#id")
    public ResponseEntity<Customer> getCustomer(@PathVariable Long id) {
        return repository.findById(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{id}/id-proof")
    public ResponseEntity<Resource> viewIdProof(@PathVariable Long id) throws IOException {
        Customer customer = repository.findById(id).orElse(null);
        if (customer == null || customer.getIdProofFilePath() == null || customer.getIdProofFilePath().isBlank()) {
            return ResponseEntity.notFound().build();
        }

        Path path = resolveStoredFile(customer.getIdProofFilePath());
        if (path == null) {
            return ResponseEntity.notFound().build();
        }

        Resource resource = new UrlResource(path.toUri());
        if (!resource.exists() || !resource.isReadable()) {
            return ResponseEntity.notFound().build();
        }

        String contentType = Files.probeContentType(path);
        if (contentType == null) {
            String lower = path.getFileName().toString().toLowerCase();
            if (lower.endsWith(".pdf")) contentType = MediaType.APPLICATION_PDF_VALUE;
            else if (lower.endsWith(".png")) contentType = MediaType.IMAGE_PNG_VALUE;
            else if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) contentType = MediaType.IMAGE_JPEG_VALUE;
            else if (lower.endsWith(".webp")) contentType = "image/webp";
            else contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }

        boolean inlineSupported = (contentType.startsWith("image/") && !contentType.startsWith("image/svg"))
                || MediaType.APPLICATION_PDF_VALUE.equals(contentType);
        String dispositionType = inlineSupported ? "inline" : "attachment";

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, dispositionType + "; filename=\"" + safeFileName(path.getFileName().toString()) + "\"")
                .body(resource);
    }

    /**
     * Finds an uploaded file from the path saved in the database. Older records hold a path
     * relative to the folder the service was started from (or a Windows path), so the file is
     * also looked up by name in the upload folder and in the usual project locations.
     */
    private Path resolveStoredFile(String stored) {
        if (stored == null || stored.isBlank()) return null;
        String cleaned = stored.trim().replace('\\', '/');
        String fileName = cleaned.substring(cleaned.lastIndexOf('/') + 1);
        if (fileName.isBlank()) return null;

        List<Path> candidates = new java.util.ArrayList<>();
        candidates.add(Paths.get(cleaned).toAbsolutePath().normalize());
        candidates.add(Paths.get(uploadDir).toAbsolutePath().normalize().resolve(fileName));
        candidates.add(Paths.get("customer-kyc-service/uploads/id_proofs").toAbsolutePath().normalize().resolve(fileName));
        candidates.add(Paths.get("../customer-kyc-service/uploads/id_proofs").toAbsolutePath().normalize().resolve(fileName));
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate) && Files.isReadable(candidate)) return candidate;
        }
        return null;
    }

    /** Keeps upload names inside the upload folder and safe to send in a header. */
    private static String safeFileName(String name) {
        return String.valueOf(name).replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private Path saveUploadedFile(String name, MultipartFile file) throws IOException {
        // Absolute path, so the saved location does not depend on where the service was started
        Path uploadPath = Paths.get(uploadDir).toAbsolutePath().normalize();
        if (!Files.exists(uploadPath)) {
            Files.createDirectories(uploadPath);
        }
        String sanitizedName = name.replaceAll("[^a-zA-Z0-9]", "");
        String fileName = sanitizedName + "_" + System.currentTimeMillis() + "_" + safeFileName(file.getOriginalFilename());
        Path filePath = uploadPath.resolve(fileName);
        Files.copy(file.getInputStream(), filePath, StandardCopyOption.REPLACE_EXISTING);
        return filePath;
    }
}
