package com.forgetops.company;

import com.forgetops.ai.TraceLog;
import com.forgetops.company.SummaryService.SummaryResult;
import com.forgetops.company.SupportAgent.ChatTurn;
import com.forgetops.vector.VectorStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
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
    private final BillingService billing;
    private final MarketingService marketing;
    private final IntentModelService model;

    public CompanyController(SupportAgent agent, SummaryService summaries, CompanyBackupService backups,
                             CompanyRepository repo, VectorStore vectors, TraceLog traces,
                             BillingService billing, MarketingService marketing, IntentModelService model) {
        this.model = model;
        this.billing = billing;
        this.marketing = marketing;
        this.agent = agent;
        this.summaries = summaries;
        this.backups = backups;
        this.repo = repo;
        this.vectors = vectors;
        this.traces = traces;
    }

    public record ChatRequest(@NotBlank @Size(max = 100) String customerRef, @Size(max = 100) String conversationId,
                              @NotBlank @Size(max = 4000) String message) {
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

    public record InvoiceRequest(@NotBlank @Size(max = 100) String customerRef, @NotBlank @Size(max = 64) String orderRef,
                                 @NotBlank @Size(max = 200) String billingName,
                                 @Positive @Max(10_000_000_000L) long amountPaise) {
    }

    public record ContactRequest(@NotBlank @Size(max = 100) String customerRef, @NotBlank @Size(max = 20) String channel,
                                 @NotBlank @Size(max = 200) String contact, @NotBlank @Size(max = 64) String segment) {
    }

    /** Day 10: the shop issues an invoice (purpose "billing"). */
    @PostMapping("/invoices")
    public ResponseEntity<CompanyModel.Invoice> invoice(@Valid @RequestBody InvoiceRequest r) {
        return ResponseEntity.status(201).body(billing.issue(r.customerRef(), r.orderRef(), r.billingName(), r.amountPaise()));
    }

    /** Day 10: add someone to a campaign (purpose "marketing"). 409 if they opted out. */
    @PostMapping("/marketing/contacts")
    public ResponseEntity<CompanyModel.MarketingContact> enrol(@Valid @RequestBody ContactRequest r) {
        return ResponseEntity.status(201).body(marketing.enrol(r.customerRef(), r.channel(), r.contact(), r.segment()));
    }

    /** Day 10: who a campaign would reach today. */
    @GetMapping("/marketing/recipients")
    public List<CompanyModel.MarketingContact> recipients(@RequestParam("segment") @Size(max = 64) String segment) {
        return marketing.recipients(segment);
    }

    public record ClassifyRequest(@NotBlank @Size(max = 4000) String message) {
    }

    /** Day 16: the nightly training run of the intent model (purpose "ai-training"). */
    @PostMapping("/model/train")
    public IntentModelService.TrainResult train() {
        return model.train();
    }

    @PostMapping("/model/classify")
    public Map<String, Object> classify(@Valid @RequestBody ClassifyRequest r) {
        return model.classify(r.message());
    }

    /** Sizes and hashes per shard; no messages. */
    @GetMapping("/model")
    public IntentModelService.ModelView model() {
        return model.view();
    }

    /** How much data the company holds in each of its stores right now. */
    @GetMapping("/state")
    public Map<String, Object> state() {
        Map<String, Object> out = new LinkedHashMap<>(repo.counts());
        out.put("vectorPoints", vectors.count(CompanyModel.COLLECTION));
        out.put("vectorSnapshots", vectors.listSnapshots(CompanyModel.COLLECTION).size());
        out.put("traceLines", traces.countLines());
        out.put("traceFile", traces.file().getFileName().toString());   // Day S: no server paths in responses
        return out;
    }
}
