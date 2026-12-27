package com.swarnakhata.loan.alert;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read only, any signed-in user: which active items are over today's gold value. */
@RestController
@RequestMapping("/api/loans/over-limit")
public class OverLimitController {

    private final AlertService alerts;

    public OverLimitController(AlertService alerts) {
        this.alerts = alerts;
    }

    @GetMapping
    public AlertService.OverLimit get() {
        return alerts.overLimit();
    }
}
