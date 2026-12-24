package com.forgetops.counsel;

import com.forgetops.counsel.CounselModel.Interpretation;
import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.counsel.CounselModel.Opinion;
import com.forgetops.counsel.CounselModel.Policy;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.security.Caller;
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

import java.security.Principal;
import java.util.List;
import java.util.UUID;

/**
 *   POST /api/v1/counsel/interpret            {"text": "..."}  what the person asked for (LLM + guardrails)
 *   GET  /api/v1/subjects/{id}/counsel        ?kind=WITHDRAW_PURPOSES&purposes=marketing  decisions (dry run)
 *   GET  /api/v1/counsel/policy               the policy in force (version, sha256, purposes, rules)
 *   POST /api/v1/counsel/ask                  Day 11: a question answered from the rulebook (CAG), with citations
 *   GET  /api/v1/counsel/rulebook             Day 11: the rulebook (version, sha256, sections)
 *   POST /api/v1/subjects/{id}/holds          place a legal hold
 *   GET  /api/v1/subjects/{id}/holds          her holds, active and released
 *   POST /api/v1/holds/{holdId}/release       release one
 */
@RestController
public class CounselController {

    public record InterpretRequest(@NotBlank @Size(max = 4000) String text) {
    }

    /** placedBy / by: optional since Day S; the caller is the one who places or releases (403 if they differ). */
    public record PlaceHold(@Size(max = 50) List<@Size(max = 100) String> stores, @NotBlank @Size(max = 100) String caseRef,
                            @Size(max = 500) String reason, @Size(max = 100) String placedBy) {
    }

    public record Release(@Size(max = 100) String by) {
    }

    /** Day 11: subjectId (optional) asks about one person's current decisions. */
    public record AskRequest(@NotBlank @Size(max = 1000) String question, UUID subjectId, RequestKind kind,
                             @Size(max = 20) List<@Size(max = 40) String> purposes) {
    }

    private final RequestInterpreter interpreter;
    private final Counsel counsel;
    private final LegalHoldService holds;
    private final CounselAdvisor advisor;

    public CounselController(RequestInterpreter interpreter, Counsel counsel, LegalHoldService holds,
                             CounselAdvisor advisor) {
        this.interpreter = interpreter;
        this.counsel = counsel;
        this.holds = holds;
        this.advisor = advisor;
    }

    @PostMapping("/api/v1/counsel/ask")
    public CounselAdvisor.Advice ask(@Valid @RequestBody AskRequest request) {
        return advisor.ask(request.question(), request.subjectId(), request.kind(), request.purposes());
    }

    @GetMapping("/api/v1/counsel/rulebook")
    public Rulebook rulebook() {
        return advisor.rulebook();
    }

    @PostMapping("/api/v1/counsel/interpret")
    public Interpretation interpret(@Valid @RequestBody InterpretRequest request) {
        return interpreter.interpret(request.text());
    }

    @GetMapping("/api/v1/subjects/{id}/counsel")
    public Opinion opinion(@PathVariable("id") UUID subjectId, @RequestParam("kind") RequestKind kind,
                           @RequestParam(value = "purposes", required = false) @Size(max = 20) List<String> purposes) {
        return counsel.opinion(subjectId, kind, purposes);
    }

    @GetMapping("/api/v1/counsel/policy")
    public Policy policy() {
        return counsel.policy();
    }

    @PostMapping("/api/v1/subjects/{id}/holds")
    @ResponseStatus(HttpStatus.CREATED)
    public LegalHold place(@PathVariable("id") UUID subjectId, @Valid @RequestBody PlaceHold request, Principal caller) {
        return holds.place(subjectId, request.stores(), request.caseRef(), request.reason(),
                Caller.resolve(caller, request.placedBy(), "placedBy"));
    }

    @GetMapping("/api/v1/subjects/{id}/holds")
    public List<LegalHold> holds(@PathVariable("id") UUID subjectId) {
        return holds.all(subjectId);
    }

    @PostMapping("/api/v1/holds/{holdId}/release")
    public LegalHold release(@PathVariable("holdId") UUID holdId, @RequestBody(required = false) @Valid Release request,
                             Principal caller) {
        return holds.release(holdId, Caller.resolve(caller, request == null ? null : request.by(), "by"));
    }
}
