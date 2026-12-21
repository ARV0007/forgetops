package com.forgetops.company;

import com.forgetops.ai.TraceLog;
import com.forgetops.company.SummaryService.SummaryResult;
import com.forgetops.company.SupportAgent.ChatTurn;
import com.forgetops.vector.VectorStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/** The demo company's own API: what its website and ops dashboard would call. */
@RestController
@RequestMapping("/api/v1/company")
public class CompanyController {

    private final SupportAgent agent;
    private final SummaryService summaries;
    private final CompanyBackupService backups;
    private final CompanyRepository repo;
    private final VectorStore vectors;
    private final TraceLog traces;

    public CompanyController(SupportAgent agent, SummaryService summaries, CompanyBackupService backups,
                             CompanyRepository repo, VectorStore vectors, TraceLog traces) {
        this.agent = agent;
        this.summaries = summaries;
        this.backups = backups;
        this.repo = repo;
        this.vectors = vectors;
        this.traces = traces;
    }

    public record ChatRequest(@NotBlank String customerRef, String conversationId, @NotBlank String message) {
    }

    @PostMapping("/chat")
    public ChatTurn chat(@Valid @RequestBody ChatRequest request) {
        return agent.handle(request.customerRef(), request.conversationId(), request.message());
    }

    @PostMapping("/summaries")
    public ResponseEntity<SummaryResult> summarise() {
        return ResponseEntity.status(201).body(summaries.run(LocalDate.now().toString()));
    }

    /** The nightly backup of the vector database (a Qdrant snapshot). */
    @PostMapping("/backups")
    public ResponseEntity<CompanyBackupService.BackupResult> backup() {
        return ResponseEntity.status(201).body(backups.backupVectors());
    }

    /** How much data the company holds in each of its stores right now. */
    @GetMapping("/state")
    public Map<String, Object> state() {
        Map<String, Object> out = new LinkedHashMap<>(repo.counts());
        out.put("vectorPoints", vectors.count(CompanyModel.COLLECTION));
        out.put("vectorSnapshots", vectors.listSnapshots(CompanyModel.COLLECTION).size());
        out.put("traceLines", traces.countLines());
        out.put("traceFile", traces.file().toAbsolutePath().toString());
        return out;
    }
}
