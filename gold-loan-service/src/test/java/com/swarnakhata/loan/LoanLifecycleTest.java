package com.swarnakhata.loan;

import com.sun.net.httpserver.HttpServer;
import com.swarnakhata.loan.auth.SessionTokens;
import com.swarnakhata.loan.service.MailService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Regression tests for the gold-item life cycle, checked against a real PostgreSQL test database:
 * create -> Pending Review -> approve (Box/Bag) -> edit (back to Pending Review) -> return gold -> delete one item.
 *
 * Needs an empty PostgreSQL database named gold_loan_test (see src/test/resources/application-test.yml).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoanLifecycleTest {

    // ---- a tiny stand-in for the customer service: every user it is asked about is an ADMIN ----
    private static final HttpServer KYC_STUB = startKycStub();

    private static HttpServer startKycStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/auth/users/", ex -> {
                byte[] body = "{\"role\":\"ADMIN\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            server.createContext("/api/customers/", ex -> {          // customer record (one customer, same for every id)
                byte[] body = "{\"name\":\"Stub Customer\",\"villageOrCity\":\"Hanamkonda\",\"phoneNumber\":\"9999900000\",\"referralName\":\"Ref Person\"}"
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("customer.service.url", () -> "http://127.0.0.1:" + KYC_STUB.getAddress().getPort());
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired SessionTokens tokens;
    @MockBean MailService mail;

    private Cookie admin;
    private Cookie staff;

    @BeforeEach
    void cleanDatabase() {
        String url = jdbc.queryForObject("SELECT current_database()", String.class);
        assertTrue(url.endsWith("_test"), "Refusing to run: the database '" + url + "' is not a *_test database");
        jdbc.execute("TRUNCATE swarna_khata.partial_payments, swarna_khata.delete_requests, swarna_khata.audit_logs, "
                + "swarna_khata.gold_loans, swarna_khata.customers RESTART IDENTITY CASCADE");
        admin = new Cookie(SessionTokens.COOKIE, tokens.create("arun", "ADMIN"));
        staff = new Cookie(SessionTokens.COOKIE, tokens.create("helper", "STAFF"));
        when(mail.isConfigured()).thenReturn(true);
    }

    // ---------------------------------------------------------------- helpers

    private long newCustomer(String name) {
        return jdbc.queryForObject("INSERT INTO swarna_khata.customers (name, village_or_city) VALUES (?, 'Hanamkonda') RETURNING customer_id",
                Long.class, name);
    }

    private MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder b) {
        return b.cookie(admin).param("performedBy", "arun");
    }

    /** Creates an item as admin and returns its loan id. */
    private long createItem(long customerId, String item, String weight, String principal, LocalDate given) throws Exception {
        MvcResult r = mvc.perform(asAdmin(multipart("/api/loans"))
                        .param("customerId", String.valueOf(customerId))
                        .param("goldDescription", item)
                        .param("goldWeightGrams", weight)
                        .param("goldRatePerGram", "7000")
                        .param("principalAmount", principal)
                        .param("moneyGivenBy", "Krishna rao")
                        .param("interestRateMonthly", "2.00")
                        .param("interestType", "SIMPLE")
                        .param("moneyGivenDate", given.toString()))
                .andReturn();
        assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());
        return jdbc.queryForObject("SELECT max(loan_id) FROM swarna_khata.gold_loans WHERE customer_id = ?", Long.class, customerId);
    }

    private int approve(long loanId, String box) throws Exception {
        MockHttpServletRequestBuilder b = asAdmin(put("/api/loans/{id}/review-approve", loanId));
        if (box != null) b.param("storageBoxOrBag", box);
        return mvc.perform(b).andReturn().getResponse().getStatus();
    }

    private int edit(long loanId, Map<String, String> fields) throws Exception {
        MockHttpServletRequestBuilder b = asAdmin(multipart(HttpMethod.PUT, "/api/loans/{id}/details", loanId));
        fields.forEach((k, v) -> b.param(k, v));
        return mvc.perform(b).andReturn().getResponse().getStatus();
    }

    private String approvalStatus(long loanId) {
        return jdbc.queryForObject("SELECT approval_status FROM swarna_khata.gold_loans WHERE loan_id = ?", String.class, loanId);
    }

    private static String firstOfMonthLabel(LocalDate given) {
        return String.format("01/%02d/%d", given.getMonthValue(), given.getYear());
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    // ---------------------------------------------------------------- tests

    @Test
    void fifteenNewCustomers_everyNewItemStartsInPendingReview() throws Exception {
        List<Long> loanIds = new ArrayList<>();
        for (int i = 1; i <= 15; i++) {
            long cust = newCustomer("Test Customer " + i);
            loanIds.add(createItem(cust, "22K Chain " + i, "5.000", String.valueOf(10000 + i * 500), LocalDate.now().minusDays(i * 20L)));
        }
        assertEquals(15, count("SELECT count(*) FROM swarna_khata.customers"));
        assertEquals(15, count("SELECT count(*) FROM swarna_khata.gold_loans"));
        assertEquals(15, count("SELECT count(*) FROM swarna_khata.gold_loans WHERE approval_status = 'PENDING_REVIEW' AND status = 'ACTIVE'"));
        assertEquals(15, count("SELECT count(*) FROM swarna_khata.audit_logs WHERE action_type = 'CREATE_LOAN' AND performed_by = 'arun'"));
        assertEquals(15, loanIds.stream().distinct().count());
    }

    @Test
    void pendingItem_cannotBeReturnedSettledOrDeleted_untilApproved() throws Exception {
        long loan = createItem(newCustomer("Pending Person"), "Ring", "3.000", "9000", LocalDate.now().minusDays(40));

        assertEquals(409, mvc.perform(asAdmin(put("/api/loans/{id}/settle", loan)).param("takingBackDate", LocalDate.now().toString())
                .param("settledAmount", "9000")).andReturn().getResponse().getStatus());
        assertEquals(409, edit(loan, Map.of("takingBackDate", LocalDate.now().toString(), "settledAmount", "9000")));
        assertEquals(409, mvc.perform(asAdmin(post("/api/loans/{id}/delete-otp", loan))).andReturn().getResponse().getStatus());

        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM swarna_khata.gold_loans WHERE loan_id = ?", String.class, loan));
        assertEquals(1, count("SELECT count(*) FROM swarna_khata.gold_loans WHERE loan_id = ?", loan));
    }

    @Test
    void approvalNeedsABoxLabel_andTheFirstOfTheGivenMonthLabelIsAccepted() throws Exception {
        LocalDate given = LocalDate.of(2026, 3, 17);
        long loan = createItem(newCustomer("Box Person"), "Bangle", "10.000", "30000", given);

        assertEquals(400, approve(loan, null), "no Box / Bag -> cannot approve");
        assertEquals(400, approve(loan, "31/02/2026"), "an impossible date is not a valid label");
        assertEquals("PENDING_REVIEW", approvalStatus(loan));

        String label = firstOfMonthLabel(given);               // 01/03/2026
        assertEquals("01/03/2026", label);
        assertEquals(200, approve(loan, label));
        assertEquals("APPROVED", approvalStatus(loan));
        assertEquals(label, jdbc.queryForObject("SELECT storage_box_or_bag FROM swarna_khata.gold_loans WHERE loan_id = ?", String.class, loan));
        assertEquals("arun", jdbc.queryForObject("SELECT reviewed_by FROM swarna_khata.gold_loans WHERE loan_id = ?", String.class, loan));
        assertEquals(1, count("SELECT count(*) FROM swarna_khata.audit_logs WHERE action_type = 'REVIEW_APPROVE_LOAN' AND entity_id = ?", loan));
    }

    @Test
    void everyEditOfAnApprovedItem_needsAReason_andSendsItBackToPendingReview() throws Exception {
        LocalDate given = LocalDate.now().minusDays(100);
        long loan = createItem(newCustomer("Edit Person"), "Chain", "8.000", "20000", given);
        assertEquals(200, approve(loan, firstOfMonthLabel(given)));

        // round 1: principal, but no reason -> refused and nothing changes
        assertEquals(400, edit(loan, Map.of("principalAmount", "25000")));
        assertEquals("APPROVED", approvalStatus(loan));
        assertEquals(0, new BigDecimal("20000").compareTo(jdbc.queryForObject(
                "SELECT principal_amount FROM swarna_khata.gold_loans WHERE loan_id = ?", BigDecimal.class, loan)));

        // round 1: with a reason -> saved, back to Pending Review, reason in the audit trail
        assertEquals(200, edit(loan, Map.of("principalAmount", "25000", "changeReason", "Customer took more money")));
        assertEquals("PENDING_REVIEW", approvalStatus(loan));
        assertEquals(0, new BigDecimal("25000").compareTo(jdbc.queryForObject(
                "SELECT principal_amount FROM swarna_khata.gold_loans WHERE loan_id = ?", BigDecimal.class, loan)));
        assertNull(jdbc.queryForObject("SELECT reviewed_by FROM swarna_khata.gold_loans WHERE loan_id = ?", String.class, loan));
        String details = jdbc.queryForObject("SELECT details FROM swarna_khata.audit_logs WHERE action_type = 'UPDATE_LOAN' AND entity_id = ? ORDER BY audit_id DESC LIMIT 1", String.class, loan);
        assertTrue(details.contains("Principal"), details);
        assertTrue(details.contains("Reason: Customer took more money"), details);
        assertTrue(details.contains("Sent back to Pending Review"), details);

        // round 2: approve again, then the customer's name was corrected (sent as customerChanges) -> Pending Review again
        assertEquals(200, approve(loan, null));
        assertEquals("APPROVED", approvalStatus(loan));
        assertEquals(200, edit(loan, Map.of("customerChanges", "Name: Edit Person -> Edit Persona", "changeReason", "Spelling corrected")));
        assertEquals("PENDING_REVIEW", approvalStatus(loan));

        // round 3: weight
        assertEquals(200, approve(loan, null));
        assertEquals(200, edit(loan, Map.of("goldWeightGrams", "8.500", "changeReason", "Re-weighed at the counter")));
        assertEquals("PENDING_REVIEW", approvalStatus(loan));

        // Box/Bag and diary page are storage notes: they do NOT need a review
        assertEquals(200, approve(loan, null));
        assertEquals(200, edit(loan, Map.of("diaryPageNumber", "Jan15/576", "storageBoxOrBag", "01/12/2026")));
        assertEquals("APPROVED", approvalStatus(loan));
    }

    @Test
    void returnGold_withExactAmountOrLess_closesTheItem() throws Exception {
        LocalDate returned = LocalDate.now();
        LocalDate given = returned.minusDays(60);
        // SIMPLE interest, 2% a month, 60 days = 2 months -> 10000 + 400 = 10400
        long exact = createItem(newCustomer("Exact Payer"), "Ring", "4.000", "10000", given);
        long less = createItem(newCustomer("Discount Payer"), "Ring", "4.000", "10000", given);
        assertEquals(200, approve(exact, firstOfMonthLabel(given)));
        assertEquals(200, approve(less, firstOfMonthLabel(given)));

        MvcResult r = mvc.perform(asAdmin(put("/api/loans/{id}/settle", exact)).param("takingBackDate", returned.toString())
                .param("settledAmount", "10400.00")).andReturn();
        assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());
        assertTrue(Pattern.compile("\"totalPayable\":10400(\\.0+)?[,}]").matcher(r.getResponse().getContentAsString()).find(), r.getResponse().getContentAsString());

        assertEquals(200, mvc.perform(asAdmin(put("/api/loans/{id}/settle", less)).param("takingBackDate", returned.toString())
                .param("settledAmount", "10000.00")).andReturn().getResponse().getStatus());   // paid less than principal + interest: allowed

        for (long id : new long[]{exact, less}) {
            assertEquals("CLOSED", jdbc.queryForObject("SELECT status FROM swarna_khata.gold_loans WHERE loan_id = ?", String.class, id));
            assertEquals(returned, jdbc.queryForObject("SELECT gold_taking_back_date FROM swarna_khata.gold_loans WHERE loan_id = ?", LocalDate.class, id));
            assertEquals(1, count("SELECT count(*) FROM swarna_khata.audit_logs WHERE action_type = 'SETTLE_LOAN' AND entity_id = ?", id));
        }
        assertEquals(0, new BigDecimal("10400.00").compareTo(jdbc.queryForObject("SELECT settled_amount FROM swarna_khata.gold_loans WHERE loan_id = ?", BigDecimal.class, exact)));
        assertEquals(0, new BigDecimal("10000.00").compareTo(jdbc.queryForObject("SELECT settled_amount FROM swarna_khata.gold_loans WHERE loan_id = ?", BigDecimal.class, less)));

        // a returned item cannot be returned twice
        assertEquals(400, mvc.perform(asAdmin(put("/api/loans/{id}/settle", exact)).param("takingBackDate", returned.toString())
                .param("settledAmount", "1")).andReturn().getResponse().getStatus());
    }

    @Test
    void returnGold_rejectsBadInput() throws Exception {
        LocalDate given = LocalDate.now().minusDays(30);
        long loan = createItem(newCustomer("Careful Person"), "Ring", "4.000", "10000", given);
        assertEquals(200, approve(loan, firstOfMonthLabel(given)));
        assertEquals(400, mvc.perform(asAdmin(put("/api/loans/{id}/settle", loan)).param("takingBackDate", LocalDate.now().toString())
                .param("settledAmount", "-5")).andReturn().getResponse().getStatus(), "negative amount");
        assertEquals(400, mvc.perform(asAdmin(put("/api/loans/{id}/settle", loan)).param("takingBackDate", LocalDate.now().plusDays(1).toString())
                .param("settledAmount", "100")).andReturn().getResponse().getStatus(), "future date");
        assertEquals(400, mvc.perform(asAdmin(put("/api/loans/{id}/settle", loan)).param("takingBackDate", given.minusDays(1).toString())
                .param("settledAmount", "100")).andReturn().getResponse().getStatus(), "before the given date");
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM swarna_khata.gold_loans WHERE loan_id = ?", String.class, loan));
    }

    @Test
    void deletingOneItem_keepsTheCustomerAndTheirOtherItems() throws Exception {
        long customer = newCustomer("Will Come Again");
        LocalDate given = LocalDate.now().minusDays(50);
        long a = createItem(customer, "Ring", "3.000", "9000", given);
        long b = createItem(customer, "Chain", "6.000", "18000", given);
        long c = createItem(customer, "Bangle", "9.000", "27000", given);
        for (long id : new long[]{a, b, c}) assertEquals(200, approve(id, firstOfMonthLabel(given)));

        // 1. ask for the code (it is e-mailed; the e-mail is captured here)
        assertEquals(200, mvc.perform(asAdmin(post("/api/loans/{id}/delete-otp", b))).andReturn().getResponse().getStatus());
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mail, atLeastOnce()).send(anyString(), anyString(), body.capture());
        Matcher m = Pattern.compile("Your delete code: (\\d{6})").matcher(body.getValue());
        assertTrue(m.find(), body.getValue());
        String code = m.group(1);

        // 2. a wrong code deletes nothing
        String wrong = code.equals("000000") ? "111111" : "000000";
        assertEquals(401, confirmDelete(b, wrong));
        assertEquals(1, count("SELECT count(*) FROM swarna_khata.gold_loans WHERE loan_id = ?", b));

        // 3. the right code deletes exactly that item
        assertEquals(200, confirmDelete(b, code));
        assertEquals(0, count("SELECT count(*) FROM swarna_khata.gold_loans WHERE loan_id = ?", b));
        assertEquals(2, count("SELECT count(*) FROM swarna_khata.gold_loans WHERE customer_id = ?", customer));
        assertEquals(1, count("SELECT count(*) FROM swarna_khata.gold_loans WHERE loan_id = ?", a));
        assertEquals(1, count("SELECT count(*) FROM swarna_khata.gold_loans WHERE loan_id = ?", c));
        assertEquals(1, count("SELECT count(*) FROM swarna_khata.customers WHERE customer_id = ?", customer), "the customer stays");
        assertEquals(1, count("SELECT count(*) FROM swarna_khata.audit_logs WHERE action_type = 'HARD_DELETE_LOAN' AND entity_id = ?", b));
        assertEquals("APPROVED", jdbc.queryForObject("SELECT status FROM swarna_khata.delete_requests WHERE loan_id = ?", String.class, b));

        // 4. the code works only once
        assertEquals(401, confirmDelete(b, code));
    }

    @Test
    void staffUsers_cannotCreateApproveOrDelete() throws Exception {
        long customer = newCustomer("Protected Person");
        long loan = createItem(customer, "Ring", "3.000", "9000", LocalDate.now().minusDays(10));

        assertEquals(403, mvc.perform(multipart("/api/loans").cookie(staff).param("customerId", String.valueOf(customer))
                .param("goldWeightGrams", "1").param("goldRatePerGram", "7000").param("moneyGivenDate", LocalDate.now().toString()))
                .andReturn().getResponse().getStatus());
        assertEquals(403, mvc.perform(put("/api/loans/{id}/review-approve", loan).cookie(staff)).andReturn().getResponse().getStatus());
        assertEquals(403, mvc.perform(post("/api/loans/{id}/delete-otp", loan).cookie(staff)).andReturn().getResponse().getStatus());
        assertEquals("PENDING_REVIEW", approvalStatus(loan));
        assertEquals(1, count("SELECT count(*) FROM swarna_khata.gold_loans"));
    }

    @Test
    void withoutASession_everythingIsRefused() throws Exception {
        assertEquals(401, mvc.perform(multipart("/api/loans").param("customerId", "1")).andReturn().getResponse().getStatus());
        assertEquals(401, mvc.perform(put("/api/loans/1/review-approve")).andReturn().getResponse().getStatus());
    }

    /** Asks for the delete code, reads it from the captured e-mail and confirms; returns the HTTP status of the confirmation. */
    private int deleteWithCode(long loanId) throws Exception {
        assertEquals(200, mvc.perform(asAdmin(post("/api/loans/{id}/delete-otp", loanId))).andReturn().getResponse().getStatus());
        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        verify(mail, timeout(5000).atLeastOnce()).send(anyString(), anyString(), bodies.capture());
        String code = null;
        for (String b : bodies.getAllValues()) {
            Matcher m = Pattern.compile("Your delete code: (\\d{6})").matcher(b);
            if (m.find()) code = m.group(1);
        }
        assertNotNull(code, "the delete code e-mail was not sent");
        return confirmDelete(loanId, code);
    }

    private int confirmDelete(long loanId, String code) throws Exception {
        return mvc.perform(asAdmin(post("/api/loans/{id}/delete-confirm", loanId))
                        .contentType("application/json").content("{\"otp\":\"" + code + "\"}"))
                .andReturn().getResponse().getStatus();
    }

    // ---------------------------------------------------------------- e-mails to the owner

    /** Waits (the e-mail is sent in the background) for one owner e-mail whose subject contains the text; returns its body. */
    private String ownerMail(String subjectPart) {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mail, timeout(5000).atLeastOnce()).sendRich(eq("owner@test.local"), contains(subjectPart), body.capture(), anyString());
        return body.getValue();
    }

    /** Same, but returns the HTML part (the one with the real tables). */
    private String ownerMailHtml(String subjectPart) {
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(mail, timeout(5000).atLeastOnce()).sendRich(eq("owner@test.local"), contains(subjectPart), anyString(), html.capture());
        return html.getValue();
    }

    @Test
    void theOwnerIsEmailed_forNewItem_edit_approval_andReturn() throws Exception {
        long customer = newCustomer("Mail Test Customer");
        LocalDate given = LocalDate.now().minusDays(60);

        long id = createItem(customer, "Gold chain", "10.000", "10000", given);
        String added = ownerMail("New customer + gold item");           // ONE e-mail: customer and gold item together
        assertTrue(added.contains("NEW customer") && added.contains("Stub Customer") && added.contains("Hanamkonda")
                && added.contains("10000") && added.contains("Gold chain"), added);
        assertTrue(added.startsWith("Hi Arun,") && added.contains("Best Regards,\nSwarna Khata Team"), added);   // greeting and signature
        String addedHtml = ownerMailHtml("New customer + gold item");
        assertTrue(addedHtml.contains("<table") && addedHtml.contains(">Customer</p>") && addedHtml.contains(">Gold item</p>"), addedHtml);
        createItem(customer, "Silver anklet", "20.000", "3000", given);       // same customer again: now an OLD customer
        String older = ownerMail("Old customer - new gold item");
        assertTrue(older.contains("OLD / existing customer (1 earlier item)") && older.contains("Silver anklet"), older);

        assertEquals(200, approve(id, firstOfMonthLabel(given)));
        String approvedMail = ownerMail("reviewed and approved");
        assertTrue(approvedMail.contains("Approved by") && approvedMail.contains("arun"), approvedMail);

        assertEquals(200, edit(id, Map.of("principalAmount", "12000", "changeReason", "Customer asked for more money")));
        String edited = ownerMail("sent back for review");
        assertTrue(edited.contains("Customer asked for more money") && edited.contains("What changed")
                && edited.contains("Field") && edited.contains("Old") && edited.contains("New")
                && edited.contains("10000") && edited.contains("12000"), edited);     // an old / new table

        assertEquals(200, approve(id, null));
        assertEquals(200, mvc.perform(asAdmin(put("/api/loans/{id}/settle", id)).param("takingBackDate", LocalDate.now().toString())
                .param("settledAmount", "12000.00")).andReturn().getResponse().getStatus());
        String returned = ownerMail("Gold returned");
        assertTrue(returned.contains("12000") && returned.contains("settled"), returned);

        assertEquals(200, deleteWithCode(id));
        String deleted = ownerMail("Item record deleted");
        assertTrue(deleted.contains("Stub Customer") && deleted.contains("customer stays"), deleted);
    }

    @Test
    void aFailedEmail_neverBreaksTheAction_andNothingIsSentWhenMailIsNotSetUp() throws Exception {
        org.mockito.Mockito.doThrow(new IllegalStateException("smtp down")).when(mail).sendRich(anyString(), anyString(), anyString(), anyString());
        long id = createItem(newCustomer("Mail Down Customer"), "Ring", "3.000", "5000", LocalDate.now().minusDays(5));
        assertEquals("PENDING_REVIEW", approvalStatus(id));                       // the item was saved although the e-mail failed

        org.mockito.Mockito.reset(mail);
        when(mail.isConfigured()).thenReturn(false);
        createItem(newCustomer("Mail Off Customer"), "Ring", "3.000", "5000", LocalDate.now().minusDays(5));
        Thread.sleep(500);
        verify(mail, never()).sendRich(anyString(), anyString(), anyString(), anyString());
    }
}
