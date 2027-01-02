package com.forgetops.adversary;

import com.forgetops.adversary.AdversaryModel.AttackReport;
import com.forgetops.adversary.AdversaryModel.ReportKind;
import com.forgetops.subject.SubjectService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Day 12: the Adversary's reports. No personal data in them: needle kinds, store names, questions with
 * her details masked, SHA-256 of each answer.
 *
 *   POST /api/v1/subjects/{id}/attacks   a BASELINE attack, before an erasure (operators; model calls)
 *        {"remember": true}              and keep what she looks like, to check another system's delete later
 *   GET  /api/v1/subjects/{id}/attacks   every report for her, newest first
 */
@RestController
@RequestMapping("/api/v1/subjects/{id}/attacks")
public class AdversaryController {

    private final Adversary adversary;
    private final SubjectService subjects;

    public AdversaryController(Adversary adversary, SubjectService subjects) {
        this.adversary = adversary;
        this.subjects = subjects;
    }

    /** Should find her: it shows the attack works, so a CLEAN after the erasure means something. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AttackReport baseline(@PathVariable UUID id, @RequestBody(required = false) AttackRequest request) {
        if (subjects.get(id).hasBeenShredded()) {
            throw new NothingToAttackWith(id);
        }
        if (request != null && Boolean.TRUE.equals(request.remember())) {
            adversary.remember(id);
        }
        return adversary.attack(id, ReportKind.BASELINE, null, 0);
    }

    public record AttackRequest(Boolean remember) {
    }

    @GetMapping
    public List<AttackReport> reports(@PathVariable UUID id) {
        return adversary.reports(id);
    }

    /** After the shred nothing can recognise her any more, which is the point of the shred. */
    public static class NothingToAttackWith extends RuntimeException {
        public NothingToAttackWith(UUID id) {
            super("Her key is destroyed, so nothing can recognise her data any more; there is nothing to attack with. "
                    + "The erasure's own attack reports are at GET /api/v1/subjects/" + id + "/attacks");
        }
    }
}
