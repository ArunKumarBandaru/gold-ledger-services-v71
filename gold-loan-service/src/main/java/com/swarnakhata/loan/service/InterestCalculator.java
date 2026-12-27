package com.swarnakhata.loan.service;

import com.swarnakhata.loan.entity.GoldLoan;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** The one place that works out how long an item has been out and how much interest it owes. */
public final class InterestCalculator {

    private InterestCalculator() {}

    /** A "year" is 360 days and a "month" is 30 days, as everywhere else in the app. */
    public static final int DAYS_PER_YEAR = 360;

    public record Result(long daysElapsed, long years, long months, long days, String durationText,
                         BigDecimal interest, BigDecimal grossPayable) {}

    public static Result calculate(GoldLoan loan, LocalDate today) {
        LocalDate endDate = loan.getGoldTakingBackDate() != null ? loan.getGoldTakingBackDate() : today;

        long daysElapsed = Math.max(ChronoUnit.DAYS.between(loan.getMoneyGivenDate(), endDate), 0);
        long years = daysElapsed / DAYS_PER_YEAR;
        long remAfterYears = daysElapsed % DAYS_PER_YEAR;
        long months = remAfterYears / 30;
        long days = remAfterYears % 30;
        String durationText = years + "y " + months + "m " + days + "d";

        BigDecimal monthlyRateFraction = loan.getInterestRateMonthly()
                .divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP);

        BigDecimal interest;
        if ("COMPOUND_YEARLY".equalsIgnoreCase(loan.getInterestType())) {
            BigDecimal annualRate = monthlyRateFraction.multiply(BigDecimal.valueOf(12));
            BigDecimal currentPrincipal = loan.getPrincipalAmount();
            for (int y = 0; y < years; y++) {
                BigDecimal yearInt = currentPrincipal.multiply(annualRate);
                currentPrincipal = currentPrincipal.add(yearInt);
            }
            BigDecimal remMonthsFraction = BigDecimal.valueOf(remAfterYears)
                    .divide(BigDecimal.valueOf(30), 8, RoundingMode.HALF_UP);
            BigDecimal remInt = currentPrincipal.multiply(monthlyRateFraction).multiply(remMonthsFraction);
            BigDecimal finalTotal = currentPrincipal.add(remInt);
            interest = finalTotal.subtract(loan.getPrincipalAmount()).setScale(2, RoundingMode.HALF_UP);
        } else {
            BigDecimal monthsFraction = BigDecimal.valueOf(daysElapsed)
                    .divide(BigDecimal.valueOf(30), 8, RoundingMode.HALF_UP);
            interest = loan.getPrincipalAmount()
                    .multiply(monthlyRateFraction)
                    .multiply(monthsFraction)
                    .setScale(2, RoundingMode.HALF_UP);
        }
        return new Result(daysElapsed, years, months, days, durationText, interest,
                loan.getPrincipalAmount().add(interest));
    }
}
