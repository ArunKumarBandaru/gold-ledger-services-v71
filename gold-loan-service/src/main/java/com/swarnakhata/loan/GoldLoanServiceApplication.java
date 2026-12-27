package com.swarnakhata.loan;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableCaching
@EnableScheduling
public class GoldLoanServiceApplication {
    public static void main(String[] args) {
        // Created / audit times and "Newly Created Today" follow the shop's clock (IST) whatever the server's zone is
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(System.getProperty("app.timezone", "Asia/Kolkata")));
        SpringApplication.run(GoldLoanServiceApplication.class, args);
    }
}
