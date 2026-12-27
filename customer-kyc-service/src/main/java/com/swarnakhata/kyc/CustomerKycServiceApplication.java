package com.swarnakhata.kyc;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;

@SpringBootApplication
@EnableCaching
public class CustomerKycServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(CustomerKycServiceApplication.class, args);
    }
}
