package com.swarnakhata.loan.alert;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin only (see SessionFilter): lets the owner run the daily checks right now. */
@RestController
@RequestMapping("/api/loans/alerts")
public class AlertController {

    private final AlertService alerts;

    public AlertController(AlertService alerts) {
        this.alerts = alerts;
    }

    @PostMapping("/run")
    public AlertService.RunSummary run() {
        return alerts.runNow();
    }
}
