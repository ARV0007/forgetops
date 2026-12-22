package com.forgetops.tracer;

import com.forgetops.tracer.TracerModel.TraceResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 *   GET /api/v1/subjects/{id}/paraphrases   dry run: what the Tracer would find, judge and do (changes nothing)
 * The answer contains the phrases about her: it is for the operator, like the lineage map.
 */
@RestController
public class TracerController {

    private final Tracer tracer;

    public TracerController(Tracer tracer) {
        this.tracer = tracer;
    }

    @GetMapping("/api/v1/subjects/{id}/paraphrases")
    public TraceResult paraphrases(@PathVariable("id") UUID subjectId) {
        return tracer.analyse(subjectId);
    }
}
