package com.forgetops.score;

import com.forgetops.score.ScoreModel.Certificate;
import com.forgetops.subject.SubjectService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Day 13: GET /api/v1/subjects/{id}/certificates: her Forget Score(s), newest first. Proofs: see NotaryController. */
@RestController
public class CertificateController {

    private final ForgetScoreService scores;
    private final SubjectService subjects;

    public CertificateController(ForgetScoreService scores, SubjectService subjects) {
        this.scores = scores;
        this.subjects = subjects;
    }

    @GetMapping("/api/v1/subjects/{id}/certificates")
    public List<Certificate> certificates(@PathVariable UUID id) {
        subjects.get(id);                       // 404 for an unknown person
        return scores.certificates(id);
    }
}
