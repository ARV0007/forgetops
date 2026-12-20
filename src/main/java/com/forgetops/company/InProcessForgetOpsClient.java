package com.forgetops.company;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectRepository;
import com.forgetops.subject.SubjectService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** ForgetOpsClient that calls the ForgetOps services directly (same JVM). */
@Component
public class InProcessForgetOpsClient implements ForgetOpsClient {

    private final SubjectRepository subjects;
    private final SubjectService subjectService;
    private final LineageService lineage;

    public InProcessForgetOpsClient(SubjectRepository subjects, SubjectService subjectService, LineageService lineage) {
        this.subjects = subjects;
        this.subjectService = subjectService;
        this.lineage = lineage;
    }

    @Override
    public UUID ensureSubject(String customerRef) {
        return subjects.findByExternalRef(customerRef)
                .map(s -> s.id())
                .orElseGet(() -> subjectService.register(customerRef).id());
    }

    @Override
    public UUID registerOriginal(UUID subjectId, String store, String locator, String purpose) {
        return lineage.recordOriginal(subjectId, store, locator, purpose).id();
    }

    @Override
    public List<UUID> derive(String store, String locator, String purpose, Collection<UUID> sourcePassportIds) {
        return lineage.derive(store, locator, purpose, new ArrayList<>(sourcePassportIds)).stream()
                .map(Passport::id)
                .toList();
    }
}
