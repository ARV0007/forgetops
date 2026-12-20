package com.vismriti.subject;

import com.vismriti.subject.SubjectViews.AddRecordRequest;
import com.vismriti.subject.SubjectViews.CreateSubjectRequest;
import com.vismriti.subject.SubjectViews.RawRecordView;
import com.vismriti.subject.SubjectViews.RecordCreated;
import com.vismriti.subject.SubjectViews.RecordView;
import com.vismriti.subject.SubjectViews.ShredResult;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/subjects")
public class SubjectController {

    private final SubjectService service;

    public SubjectController(SubjectService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<Subject> create(@Valid @RequestBody CreateSubjectRequest request) {
        Subject subject = service.register(request.externalRef());
        return ResponseEntity.created(URI.create("/api/v1/subjects/" + subject.id())).body(subject);
    }

    @GetMapping
    public List<Subject> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    public Subject get(@PathVariable("id") UUID id) {
        return service.get(id);
    }

    @PostMapping("/{id}/records")
    public ResponseEntity<RecordCreated> addRecord(@PathVariable("id") UUID id,
                                                   @Valid @RequestBody AddRecordRequest request) {
        UUID recordId = service.addRecord(id, request.field(), request.value(), request.purpose());
        return ResponseEntity.status(201).body(new RecordCreated(recordId, id));
    }

    @GetMapping("/{id}/records")
    public List<RecordView> records(@PathVariable("id") UUID id) {
        return service.readRecords(id);
    }

    /** The "backup view": shows the stored bytes are still there after shredding. */
    @GetMapping("/{id}/records/raw")
    public List<RawRecordView> rawRecords(@PathVariable("id") UUID id) {
        return service.rawRecords(id);
    }

    @PostMapping("/{id}/shred")
    public ShredResult shred(@PathVariable("id") UUID id) {
        return service.shred(id);
    }
}
