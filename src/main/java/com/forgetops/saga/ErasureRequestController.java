package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.ErasureStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The erasure request lifecycle:
 *   POST /erasure          start: returns the dry-run plan, state AWAITING_APPROVAL
 *   GET  /erasure          status at any moment (a Temporal query)
 *   POST /erasure/approve  a DIFFERENT person approves (four-eyes rule)
 *   POST /erasure/reject   nothing is touched
 *   POST /erasure/retry    only when BLOCKED, after someone fixed the cause
 */
@RestController
@RequestMapping("/api/v1/subjects/{id}/erasure")
public class ErasureRequestController {

    private final ErasureService erasures;

    public ErasureRequestController(ErasureService erasures) {
        this.erasures = erasures;
    }

    public record StartRequest(@NotBlank String requestedBy, String reason) {
    }

    public record Decision(@NotBlank String by, String reason) {
    }

    @PostMapping
    public ResponseEntity<ErasureStatus> start(@PathVariable("id") UUID subjectId,
                                               @Valid @RequestBody StartRequest request) {
        return ResponseEntity.accepted().body(erasures.start(subjectId, request.requestedBy(), request.reason()));
    }

    @GetMapping
    public ErasureStatus status(@PathVariable("id") UUID subjectId) {
        return erasures.status(subjectId);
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
