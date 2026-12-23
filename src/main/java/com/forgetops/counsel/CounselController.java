package com.forgetops.counsel;

import com.forgetops.counsel.CounselModel.Interpretation;
import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.counsel.CounselModel.Opinion;
import com.forgetops.counsel.CounselModel.Policy;
import com.forgetops.counsel.CounselModel.RequestKind;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 *   POST /api/v1/counsel/interpret            {"text": "..."}  what the person asked for (LLM + guardrails)
 *   GET  /api/v1/subjects/{id}/counsel        ?kind=WITHDRAW_PURPOSES&purposes=marketing  decisions (dry run)
 *   GET  /api/v1/counsel/policy               the policy in force (version, sha256, purposes, rules)
 *   POST /api/v1/subjects/{id}/holds          place a legal hold
 *   GET  /api/v1/subjects/{id}/holds          her holds, active and released
 *   POST /api/v1/holds/{holdId}/release       release one
 */
@RestController
public class CounselController {

    public record InterpretRequest(@NotBlank @Size(max = 4000) String text) {
    }

    public record PlaceHold(List<String> stores, @NotBlank String caseRef, String reason, @NotBlank String placedBy) {
    }

    public record Release(@NotBlank String by) {
    }

    private final RequestInterpreter interpreter;
    private final Counsel counsel;
    private final LegalHoldService holds;

    public CounselController(RequestInterpreter interpreter, Counsel counsel, LegalHoldService holds) {
        this.interpreter = interpreter;
        this.counsel = counsel;
        this.holds = holds;
    }

    @PostMapping("/api/v1/counsel/interpret")
    public Interpretation interpret(@Valid @RequestBody InterpretRequest request) {
        return interpreter.interpret(request.text());
    }

    @GetMapping("/api/v1/subjects/{id}/counsel")
    public Opinion opinion(@PathVariable("id") UUID subjectId, @RequestParam("kind") RequestKind kind,
                           @RequestParam(value = "purposes", required = false) List<String> purposes) {
        return counsel.opinion(subjectId, kind, purposes);
    }

    @GetMapping("/api/v1/counsel/policy")
    public Policy policy() {
        return counsel.policy();
    }

    @PostMapping("/api/v1/subjects/{id}/holds")
    @ResponseStatus(HttpStatus.CREATED)
    public LegalHold place(@PathVariable("id") UUID subjectId, @Valid @RequestBody PlaceHold request) {
        return holds.place(subjectId, request.stores(), request.caseRef(), request.reason(), request.placedBy());
    }

    @GetMapping("/api/v1/subjects/{id}/holds")
    public List<LegalHold> holds(@PathVariable("id") UUID subjectId) {
        return holds.all(subjectId);
    }

    @PostMapping("/api/v1/holds/{holdId}/release")
    public LegalHold release(@PathVariable("holdId") UUID holdId, @Valid @RequestBody Release request) {
        return holds.release(holdId, request.by());
    }
}
