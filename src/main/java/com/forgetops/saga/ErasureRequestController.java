package com.forgetops.saga;

import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.RetentionStatus;
import com.forgetops.security.Caller;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

/**
 * The erasure request lifecycle:
 *   POST /erasure          start: returns the dry-run plan, state AWAITING_APPROVAL
 *   GET  /erasure          status at any moment (a Temporal query)
 *   POST /erasure/approve  a DIFFERENT person approves (four-eyes rule)
 *   POST /erasure/reject   nothing is touched
 *   POST /erasure/retry    only when BLOCKED, after someone fixed the cause
 *   GET  /erasure/retention   Day 10: her retention timer (copies kept by law, and when they go)
 *
 * Day 10: the start request says WHAT she asked for: kind ERASE_ALL ("forget me", the default) or
 * WITHDRAW_PURPOSES with the purposes she withdraws (e.g. ["marketing"]).
 */
@RestController
@RequestMapping("/api/v1/subjects/{id}/erasure")
public class ErasureRequestController {

    private final ErasureService erasures;

    public ErasureRequestController(ErasureService erasures) {
        this.erasures = erasures;
    }

    /**
     * requestedBy / by are optional since Day S: who asks or decides is the authenticated caller. If sent,
     * they must name the caller (403 otherwise), so an old client that sends its own name keeps working.
     */
    public record StartRequest(@Size(max = 100) String requestedBy, @Size(max = 500) String reason, RequestKind kind,
                               @Size(max = 20) List<@Size(max = 40) String> purposes) {
    }

    public record Decision(@Size(max = 100) String by, @Size(max = 500) String reason) {
    }

    @PostMapping
    public ResponseEntity<ErasureStatus> start(@PathVariable("id") UUID subjectId,
                                               @Valid @RequestBody StartRequest request, Principal caller) {
        String requestedBy = Caller.resolve(caller, request.requestedBy(), "requestedBy");
        return ResponseEntity.accepted().body(erasures.start(subjectId, requestedBy, request.reason(),
                request.kind(), request.purposes()));
    }

    @GetMapping
    public ErasureStatus status(@PathVariable("id") UUID subjectId) {
        return erasures.status(subjectId);
    }

    @GetMapping("/retention")
    public RetentionStatus retention(@PathVariable("id") UUID subjectId) {
        return erasures.retention(subjectId);
    }

    @PostMapping("/approve")
    public ErasureStatus approve(@PathVariable("id") UUID subjectId, @Valid @RequestBody Decision decision,
                                 Principal caller) {
        return erasures.approve(subjectId, Caller.resolve(caller, decision.by(), "by"));
    }

    @PostMapping("/reject")
    public ErasureStatus reject(@PathVariable("id") UUID subjectId, @Valid @RequestBody Decision decision,
                                Principal caller) {
        return erasures.reject(subjectId, Caller.resolve(caller, decision.by(), "by"), decision.reason());
    }

    @PostMapping("/retry")
    public ErasureStatus retry(@PathVariable("id") UUID subjectId, @Valid @RequestBody Decision decision,
                               Principal caller) {
        return erasures.retry(subjectId, Caller.resolve(caller, decision.by(), "by"));
    }
}
