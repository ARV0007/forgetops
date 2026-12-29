package com.forgetops.keyaudit;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Day 20: compare the key vault with our own records now (admin), and what earlier audits found. */
@RestController
@RequestMapping("/api/v1/keys")
public class KeyAuditController {

    private final KeyAudit audit;

    public KeyAuditController(KeyAudit audit) {
        this.audit = audit;
    }

    @PostMapping("/audit")
    public KeyAudit.Report run() {
        return audit.run();
    }

    @GetMapping("/incidents")
    public List<KeyIncident> incidents() {
        return audit.incidents();
    }
}
