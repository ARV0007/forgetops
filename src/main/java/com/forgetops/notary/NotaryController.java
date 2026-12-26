package com.forgetops.notary;

import com.forgetops.notary.NotaryModel.Audit;
import com.forgetops.notary.NotaryModel.Consistency;
import com.forgetops.notary.NotaryModel.PublicLog;
import com.forgetops.notary.NotaryModel.Receipt;
import com.forgetops.notary.NotaryModel.TreeHead;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * Day 14: receipts and the transparency log. No personal data in any answer.
 *
 *   GET  /api/v1/certificates/{id}/receipt          everything needed to check it offline
 *   GET  /api/v1/public/log?since=5                 no key needed (Day 15): keys, latest head, proof since size 5
 *   GET  /api/v1/log/head                           the latest signed head
 *   GET  /api/v1/log/consistency?first=2&second=5   proof that the log only grew
 *   GET  /api/v1/log/audit                          recompute the whole log
 *   POST /api/v1/log/pending                        sign certificates issued while the vault was down (admin)
 */
@RestController
public class NotaryController {

    private final Notary notary;

    public NotaryController(Notary notary) {
        this.notary = notary;
    }

    @GetMapping("/api/v1/certificates/{id}/receipt")
    public Receipt receipt(@PathVariable UUID id) {
        return notary.receipt(id);
    }

    @GetMapping("/api/v1/public/log")
    public PublicLog publicLog(@RequestParam long since) {
        return notary.publicLog(since);
    }

    @GetMapping("/api/v1/log/head")
    public TreeHead head() {
        return notary.head();
    }

    @GetMapping("/api/v1/log/consistency")
    public Consistency consistency(@RequestParam long first, @RequestParam long second) {
        return notary.consistency(first, second);
    }

    @GetMapping("/api/v1/log/audit")
    public Audit audit() {
        return notary.audit();
    }

    @PostMapping("/api/v1/log/pending")
    public Map<String, Integer> pending() {
        return Map.of("signedNow", notary.notarizePending());
    }
}
