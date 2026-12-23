package com.forgetops.tracer;

import com.forgetops.evidence.EvidenceLocker;
import com.forgetops.evidence.EvidenceLocker.LockerStatus;
import com.forgetops.tracer.TracerModel.TraceResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 *   GET /api/v1/subjects/{id}/paraphrases   dry run: what the Tracer would find, judge and do (changes nothing)
 *   GET /api/v1/subjects/{id}/evidence      how many confirmed phrases are kept, and how many are still readable
 * The paraphrase answer contains the phrases about her: it is for the operator, like the lineage map.
 * The evidence answer never does: counts only.
 */
@RestController
public class TracerController {

    private final Tracer tracer;
    private final EvidenceLocker locker;

    public TracerController(Tracer tracer, EvidenceLocker locker) {
        this.tracer = tracer;
        this.locker = locker;
    }

    @GetMapping("/api/v1/subjects/{id}/paraphrases")
    public TraceResult paraphrases(@PathVariable("id") UUID subjectId) {
        return tracer.analyse(subjectId);
    }

    @GetMapping("/api/v1/subjects/{id}/evidence")
    public LockerStatus evidence(@PathVariable("id") UUID subjectId) {
        return locker.status(subjectId);
    }
}
