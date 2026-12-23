package com.forgetops.saga;

import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.RetentionStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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

    public record StartRequest(@NotBlank String requestedBy, String reason, RequestKind kind, List<String> purposes) {
    }

    public record Decision(@NotBlank String by, String reason) {
    }

    @PostMapping
    public ResponseEntity<ErasureStatus> start(@PathVariable("id") UUID subjectId,
                                               @Valid @RequestBody StartRequest request) {
        return ResponseEntity.accepted().body(erasures.start(subjectId, request.requestedBy(), request.reason(),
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
    public ErasureStatus approve(@PathVariable("id") UUID subjectId, @Valid @RequestBody Decision decision) {
        return erasures.approve(subjectId, decision.by());
    }

    @PostMapping("/reject")
    public ErasureStatus reject(@PathVariable("id") UUID subjectId, @Valid @RequestBody Decision decision) {
        return erasures.reject(subjectId, decision.by(), decision.reason());
    }

    @PostMapping("/retry")
    public ErasureStatus retry(@PathVariable("id") UUID subjectId, @Valid @RequestBody Decision decision) {
        return erasures.retry(subjectId, decision.by());
    }
}
