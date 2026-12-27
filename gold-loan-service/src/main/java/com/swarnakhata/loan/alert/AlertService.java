package com.swarnakhata.loan.alert;

import com.swarnakhata.loan.entity.GoldLoan;
import com.swarnakhata.loan.repository.GoldLoanRepository;
import com.swarnakhata.loan.service.GoldRateService;
import com.swarnakhata.loan.service.InterestCalculator;
import com.swarnakhata.loan.service.MailService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Two e-mails, sent only to ALERT_EMAIL_TO (the owner), each once per item:
 *  - "One year crossed": an item still with us has been out for a full year (360 days).
 *  - "Amount limit is crossed": principal + interest is now more than today's gold rate x weight.
 */
@Service
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

    public record RunSummary(boolean emailConfigured, boolean ownerAddressSet, int itemsChecked,
                             int oneYearSent, int amountSent, int failed, String rateInfo) {}

    private final GoldLoanRepository loans;
    private final JdbcTemplate jdbc;
    private final MailService mail;
    private final GoldRateService rates;
    private final String ownerEmail;
    private final Object runLock = new Object();

    public AlertService(GoldLoanRepository loans, JdbcTemplate jdbc, MailService mail, GoldRateService rates,
                        @Value("${app.alerts.email-to:}") String ownerEmail) {
        this.loans = loans;
        this.jdbc = jdbc;
        this.mail = mail;
        this.rates = rates;
        this.ownerEmail = ownerEmail == null ? "" : ownerEmail.trim();
    }

    @Scheduled(cron = "${app.alerts.cron:0 0 9 * * *}")
    public void scheduledRun() {
        try {
            RunSummary r = runNow();
            log.info("Daily alerts: {}", r);
        } catch (RuntimeException e) {
            log.error("Daily alerts failed: {}", e.toString());
        }
    }

    @CacheEvict(value = {"allLoans", "loansByYear", "loansByDay", "loansCreatedByDay", "loansByCustomer"}, allEntries = true)
    public RunSummary runNow() {
        synchronized (runLock) {
            if (ownerEmail.isEmpty() || !mail.isConfigured()) {
                log.warn("Alerts skipped: set ALERT_EMAIL_TO and MAIL_HOST / MAIL_FROM to receive them.");
                return new RunSummary(mail.isConfigured(), !ownerEmail.isEmpty(), 0, 0, 0, 0, "-");
            }
            LocalDate today = LocalDate.now();
            List<GoldLoan> active = loans.findActiveLoans();
            Optional<BigDecimal> rate24 = rates.rate24kPerGram();
            String rateInfo = rate24.map(r -> "₹" + r + " per gram (24K) from " + rates.sourceDescription())
                    .orElse("no gold rate available, amount check skipped");

            // Work out what is due first, so customers are looked up once and only when needed
            Map<Long, InterestCalculator.Result> calc = new HashMap<>();
            Set<Long> customerIds = new HashSet<>();
            for (GoldLoan l : active) {
                InterestCalculator.Result c = InterestCalculator.calculate(l, today);
                calc.put(l.getLoanId(), c);
                if (needsOneYear(l, c) || (rate24.isPresent() && needsAmount(l, c, rate24.get()))) customerIds.add(l.getCustomerId());
            }
            Map<Long, Map<String, Object>> customers = customerInfo(customerIds);

            int oneYear = 0, amount = 0, failed = 0;
            for (GoldLoan l : active) {
                InterestCalculator.Result c = calc.get(l.getLoanId());
                Map<String, Object> cust = customers.getOrDefault(l.getCustomerId(), Map.of());

                if (needsOneYear(l, c)) {
                    if (send("One year crossed", l, c, cust, null, null, "One year crossed")) {
                        l.setOneYearAlertSentAt(LocalDateTime.now());
                        loans.save(l);
                        oneYear++;
                    } else failed++;
                }
                if (rate24.isPresent() && needsAmount(l, c, rate24.get())) {
                    BigDecimal worth = goldWorth(l, rate24.get());
                    if (send("Amount limit is crossed", l, c, cust, rate24.get(), worth, "Amount limit is crossed")) {
                        l.setAmountAlertSentAt(LocalDateTime.now());
                        loans.save(l);
                        amount++;
                    } else failed++;
                }
            }
            return new RunSummary(true, true, active.size(), oneYear, amount, failed, rateInfo);
        }
    }

    public record OverLimitItem(Long loanId, BigDecimal goldWorth, BigDecimal payable) {}
    public record OverLimit(boolean rateAvailable, String rateInfo, List<OverLimitItem> items) {}

    /** Active items whose principal + interest is above today's gold rate x weight (whether or not the e-mail was sent). */
    public OverLimit overLimit() {
        Optional<BigDecimal> rate24 = rates.rate24kPerGram();
        if (rate24.isEmpty()) return new OverLimit(false, "No gold rate available right now", List.of());
        LocalDate today = LocalDate.now();
        List<OverLimitItem> out = new ArrayList<>();
        for (GoldLoan l : loans.findActiveLoans()) {
            InterestCalculator.Result c = InterestCalculator.calculate(l, today);
            BigDecimal worth = goldWorth(l, rate24.get());
            if (c.grossPayable().compareTo(worth) > 0) out.add(new OverLimitItem(l.getLoanId(), worth, c.grossPayable()));
        }
        return new OverLimit(true, "₹" + rate24.get() + " per gram (24K) from " + rates.sourceDescription(), out);
    }

    private boolean needsOneYear(GoldLoan l, InterestCalculator.Result c) {
        return l.getOneYearAlertSentAt() == null && c.daysElapsed() >= InterestCalculator.DAYS_PER_YEAR;
    }

    private boolean needsAmount(GoldLoan l, InterestCalculator.Result c, BigDecimal rate24) {
        return l.getAmountAlertSentAt() == null && c.grossPayable().compareTo(goldWorth(l, rate24)) > 0;
    }

    private BigDecimal goldWorth(GoldLoan l, BigDecimal rate24) {
        return rate24.multiply(rates.karatFactor(l.getGoldDescription())).multiply(l.getGoldWeightGrams())
                .setScale(2, RoundingMode.HALF_UP);
    }

    private boolean send(String subjectText, GoldLoan l, InterestCalculator.Result c, Map<String, Object> cust,
                         BigDecimal rate24, BigDecimal worth, String headline) {
        StringBuilder b = new StringBuilder();
        b.append(headline).append("\n\n");
        b.append("CUSTOMER\n");
        b.append("  Customer ID : ").append(l.getCustomerId()).append('\n');
        b.append("  Name        : ").append(val(cust.get("name"))).append('\n');
        b.append("  Village/City: ").append(val(cust.get("village_or_city"))).append('\n');
        b.append("  Phone       : ").append(val(cust.get("phone_number"))).append('\n');
        b.append("\nGOLD\n");
        b.append("  Loan #      : ").append(l.getLoanId()).append('\n');
        b.append("  Item        : ").append(val(l.getGoldDescription())).append('\n');
        b.append("  Weight      : ").append(l.getGoldWeightGrams()).append(" g\n");
        b.append("  Box / Bag   : ").append(val(l.getStorageBoxOrBag())).append('\n');
        b.append("  Diary page  : ").append(val(l.getDiaryPageNumber())).append('\n');
        b.append("\nMONEY\n");
        b.append("  Given on    : ").append(l.getMoneyGivenDate().format(DATE)).append(" (").append(c.durationText()).append(" ago)\n");
        b.append("  Principal   : ₹").append(l.getPrincipalAmount()).append('\n');
        b.append("  Interest    : ₹").append(c.interest()).append(" (").append(l.getInterestRateMonthly()).append("% per month, ")
                .append(l.getInterestType()).append(")\n");
        b.append("  Principal + Interest: ₹").append(c.grossPayable()).append('\n');
        if (worth != null) {
            b.append("\nGOLD VALUE TODAY\n");
            b.append("  Rate        : ₹").append(rate24).append(" per gram (24K), ").append(rates.sourceDescription()).append('\n');
            b.append("  Value of this gold (rate x weight): ₹").append(worth).append('\n');
            b.append("  Money given is more than the gold is worth by ₹").append(c.grossPayable().subtract(worth)).append('\n');
        }
        try {
            mail.send(ownerEmail, subjectText + " - Loan #" + l.getLoanId() + " - " + val(cust.get("name")), b.toString());
            return true;
        } catch (RuntimeException e) {
            log.error("Alert e-mail for loan #{} failed: {}", l.getLoanId(), e.getMessage());
            return false; // not marked as sent, so tomorrow's run tries again
        }
    }

    private Map<Long, Map<String, Object>> customerInfo(Set<Long> ids) {
        Map<Long, Map<String, Object>> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT customer_id, name, village_or_city, phone_number FROM swarna_khata.customers WHERE customer_id IN (" + marks + ")",
                ids.toArray())) {
            out.put(((Number) row.get("customer_id")).longValue(), row);
        }
        return out;
    }

    private static String val(Object o) {
        return o == null || o.toString().isBlank() ? "-" : o.toString();
    }
}
