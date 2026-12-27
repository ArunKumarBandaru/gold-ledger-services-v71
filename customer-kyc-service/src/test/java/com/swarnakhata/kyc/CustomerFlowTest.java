package com.swarnakhata.kyc;

import com.swarnakhata.kyc.auth.SessionTokens;
import com.swarnakhata.kyc.service.MailService;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.mock.mockito.MockBean;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * Regression tests for customers (customer name is the one unique key; Aadhaar and ID proof are optional),
 * checked against a real PostgreSQL test database built by Flyway (so every migration is exercised too).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CustomerFlowTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired SessionTokens tokens;
    @MockBean MailService mail;

    private Cookie admin;
    private Cookie staff;

    @BeforeEach
    void cleanDatabase() {
        String db = jdbc.queryForObject("SELECT current_database()", String.class);
        assertTrue(db.endsWith("_test"), "Refusing to run: the database '" + db + "' is not a *_test database");
        jdbc.execute("TRUNCATE swarna_khata.customers RESTART IDENTITY CASCADE");
        admin = new Cookie(SessionTokens.COOKIE, tokens.create("arun", "ADMIN"));
        staff = new Cookie(SessionTokens.COOKIE, tokens.create("helper", "STAFF"));
        when(mail.isConfigured()).thenReturn(true);
    }

    private MvcResult create(String... nameAndFields) throws Exception {
        MockHttpServletRequestBuilder b = multipart("/api/customers").cookie(admin);
        b.param("name", nameAndFields[0]);
        for (int i = 1; i + 1 < nameAndFields.length; i += 2) b.param(nameAndFields[i], nameAndFields[i + 1]);
        return mvc.perform(b).andReturn();
    }

    private long idOf(String name) {
        return jdbc.queryForObject("SELECT customer_id FROM swarna_khata.customers WHERE name = ?", Long.class, name);
    }

    private int count() {
        return jdbc.queryForObject("SELECT count(*) FROM swarna_khata.customers", Integer.class);
    }

    private MvcResult rename(long id, String newName) throws Exception {
        return mvc.perform(multipart(HttpMethod.PUT, "/api/customers/{id}", id).cookie(admin)
                .param("name", newName).param("defaultInterestRateMonthly", "2.00")
                .param("changeReason", "Spelling corrected")).andReturn();
    }

    @Test
    void fifteenNewCustomers_withOnlyAName_areSaved() throws Exception {
        for (int i = 1; i <= 15; i++) {
            MvcResult r = create("Test Customer " + i);
            assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());
        }
        assertEquals(15, count());
        // everything except the name is optional
        assertEquals(15, jdbc.queryForObject("SELECT count(*) FROM swarna_khata.customers WHERE age IS NULL AND village_or_city IS NULL "
                + "AND phone_number IS NULL AND aadhaar_number IS NULL AND referral_aadhaar_number IS NULL "
                + "AND id_proof_type IS NULL AND id_proof_file_path IS NULL", Integer.class));
        assertEquals(0, new BigDecimal("2.00").compareTo(jdbc.queryForObject(
                "SELECT default_interest_rate_monthly FROM swarna_khata.customers WHERE name = 'Test Customer 1'", BigDecimal.class)));
    }

    @Test
    void fullDetailsAndIdPhoto_areStored() throws Exception {
        MockHttpServletRequestBuilder b = multipart("/api/customers").file(new MockMultipartFile("idProofFile", "id.png", "image/png", new byte[]{1, 2, 3}))
                .cookie(admin).param("name", "Full Details").param("age", "42").param("villageOrCity", "Hanamkonda")
                .param("phoneNumber", "9876543210").param("referralName", "Srinivas").param("idProofType", "voter_id")
                .param("aadhaarNumber", "1234 5678 9012").param("referralAadhaarNumber", "999988887777");
        assertEquals(200, mvc.perform(b).andReturn().getResponse().getStatus());
        assertEquals("VOTER_ID", jdbc.queryForObject("SELECT id_proof_type FROM swarna_khata.customers WHERE name = 'Full Details'", String.class));
        assertEquals("123456789012", jdbc.queryForObject("SELECT aadhaar_number FROM swarna_khata.customers WHERE name = 'Full Details'", String.class));
        assertEquals("999988887777", jdbc.queryForObject("SELECT referral_aadhaar_number FROM swarna_khata.customers WHERE name = 'Full Details'", String.class));
        assertNotNull(jdbc.queryForObject("SELECT id_proof_file_path FROM swarna_khata.customers WHERE name = 'Full Details'", String.class),
                "the uploaded ID photo must be saved");
    }

    @Test
    void aadhaarIsOptional_notUnique_andMustBe12DigitsWhenGiven() throws Exception {
        assertEquals(400, create("Bad Aadhaar", "aadhaarNumber", "123").getResponse().getStatus());
        assertEquals(0, count());
        assertEquals(200, create("Family One", "aadhaarNumber", "111122223333").getResponse().getStatus());
        assertEquals(200, create("Family Two", "aadhaarNumber", "111122223333").getResponse().getStatus());   // same number twice is fine
        assertEquals(2, count());
        MvcResult found = mvc.perform(get("/api/customers/by-aadhaar/111122223333").cookie(admin)).andReturn();
        assertEquals(200, found.getResponse().getStatus());
        assertTrue(found.getResponse().getContentAsString().contains("Family One") && found.getResponse().getContentAsString().contains("Family Two"));
    }

    @Test
    void customerName_isUnique_ignoringCaseAndExtraSpaces() throws Exception {
        assertEquals(200, create("Ramesh Kumar").getResponse().getStatus());
        for (String again : new String[]{"Ramesh Kumar", "ramesh kumar", "  RAMESH   KUMAR ", "Ramesh  Kumar"}) {
            MvcResult r = create(again);
            assertEquals(409, r.getResponse().getStatus(), again);
            assertTrue(r.getResponse().getContentAsString().contains("already exists"), r.getResponse().getContentAsString());
        }
        assertEquals(1, count());
        assertEquals(200, create("Ramesh Kumar Reddy").getResponse().getStatus());   // a different name is fine
        assertEquals(2, count());
    }

    @Test
    void editingACustomer_renames_butCannotTakeAnotherCustomersName() throws Exception {
        create("Old Name");
        create("Other Person");
        long id = idOf("Old Name");

        assertEquals(409, rename(id, "other person").getResponse().getStatus());
        assertEquals("Old Name", jdbc.queryForObject("SELECT name FROM swarna_khata.customers WHERE customer_id = ?", String.class, id));

        assertEquals(200, rename(id, "New Name").getResponse().getStatus());
        assertEquals("New Name", jdbc.queryForObject("SELECT name FROM swarna_khata.customers WHERE customer_id = ?", String.class, id));

        assertEquals(200, rename(id, "New Name").getResponse().getStatus());          // saving without changing the name is fine
        assertEquals(2, count());
    }

    @Test
    void databaseItself_refusesTwoCustomersWithTheSameName() {
        jdbc.update("INSERT INTO swarna_khata.customers (name, default_interest_rate_monthly) VALUES ('Same Person', 2)");
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO swarna_khata.customers (name, default_interest_rate_monthly) VALUES ('  SAME PERSON ', 2)"));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE schemaname = 'swarna_khata' AND indexname = 'ux_customers_name_lower'", Integer.class));
    }

    @Test
    void allMigrationsRan() {
        assertEquals(15, jdbc.queryForObject("SELECT max(version::int) FROM swarna_khata.flyway_schema_history WHERE success", Integer.class));
    }

    @Test
    void onlyAdminsCanAddOrEditCustomers_andASessionIsRequired() throws Exception {
        assertEquals(403, mvc.perform(multipart("/api/customers").cookie(staff).param("name", "Sneaky")).andReturn().getResponse().getStatus());
        assertEquals(401, mvc.perform(multipart("/api/customers").param("name", "Anonymous")).andReturn().getResponse().getStatus());
        assertEquals(0, count());
    }

    @Test
    void ownerIsEmailed_whenACustomerIsAdded_andWhenOneIsEditedWithAReason() throws Exception {
        create("Mailed Customer", "villageOrCity", "Hanamkonda");
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mail, timeout(5000).atLeastOnce()).sendRich(eq("owner@test.local"), contains("New customer added"), body.capture(), org.mockito.ArgumentMatchers.anyString());
        assertTrue(body.getValue().contains("Mailed Customer") && body.getValue().contains("Hanamkonda"), body.getValue());

        long id = idOf("Mailed Customer");
        // a change without a purpose is refused and nothing is saved
        MvcResult noReason = mvc.perform(multipart(HttpMethod.PUT, "/api/customers/{id}", id).cookie(admin)
                .param("name", "Mailed Customer").param("phoneNumber", "9999999999").param("defaultInterestRateMonthly", "2.00")).andReturn();
        assertEquals(400, noReason.getResponse().getStatus());
        assertNull(jdbc.queryForObject("SELECT phone_number FROM swarna_khata.customers WHERE customer_id = ?", String.class, id));

        MvcResult ok = mvc.perform(multipart(HttpMethod.PUT, "/api/customers/{id}", id).cookie(admin)
                .param("name", "Mailed Customer").param("phoneNumber", "9999999999").param("defaultInterestRateMonthly", "2.00")
                .param("changeReason", "New phone number given by customer")).andReturn();
        assertEquals(200, ok.getResponse().getStatus());
        assertEquals("9999999999", jdbc.queryForObject("SELECT phone_number FROM swarna_khata.customers WHERE customer_id = ?", String.class, id));
        ArgumentCaptor<String> edit = ArgumentCaptor.forClass(String.class);
        verify(mail, timeout(5000).atLeastOnce()).sendRich(eq("owner@test.local"), contains("Customer edited"), edit.capture(), org.mockito.ArgumentMatchers.anyString());
        assertTrue(edit.getValue().contains("New phone number given by customer") && edit.getValue().contains("Phone")
                && edit.getValue().contains("Old") && edit.getValue().contains("New") && edit.getValue().contains("9999999999")
                && edit.getValue().startsWith("Hi Arun,") && edit.getValue().contains("Swarna Khata Team"), edit.getValue());

        // saving without changing anything needs no reason
        assertEquals(200, mvc.perform(multipart(HttpMethod.PUT, "/api/customers/{id}", id).cookie(admin)
                .param("name", "Mailed Customer").param("phoneNumber", "9999999999").param("defaultInterestRateMonthly", "2.00")).andReturn().getResponse().getStatus());
    }
}
