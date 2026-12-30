package com.forgetops.testsupport;

import com.forgetops.adversary.AdversaryModel.AttackReport;
import com.forgetops.adversary.AttackRepository;
import com.forgetops.counsel.Counsel;
import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.counsel.CounselModel.Policy;
import com.forgetops.counsel.LegalHoldRepository;
import com.forgetops.counsel.LegalHoldService;
import com.forgetops.counsel.PolicyLoader;
import com.forgetops.evidence.EvidenceRepository.EvidenceRow;
import com.forgetops.evidence.EvidenceRepository;
import com.forgetops.lineage.LineageModel.DataStore;
import com.forgetops.lineage.LineageModel.ErasureMethod;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.PassportRepository;
import com.forgetops.lineage.StoreRepository;
import com.forgetops.regression.GoldenModel.Result;
import com.forgetops.regression.GoldenModel.Stored;
import com.forgetops.regression.GoldenRepository;
import com.forgetops.notary.NotaryModel.LogEntry;
import com.forgetops.notary.NotaryModel.NotaryKey;
import com.forgetops.notary.NotaryModel.TreeHead;
import com.forgetops.notary.NotaryRepository;
import com.forgetops.score.CertificateRepository;
import com.forgetops.score.ScoreModel.Certificate;
import com.forgetops.subject.PersonalRecordRow;
import com.forgetops.subject.Subject;
import com.forgetops.subject.SubjectRepository;
import com.forgetops.subject.SubjectService;
import com.forgetops.subject.SubjectStatus;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * In-memory stand-ins for the repositories, so unit tests run without Postgres.
 * They behave like the SQL versions for everything the services rely on.
 */
public final class Fakes {

    private Fakes() {
    }

    public static class FakeSubjectRepository extends SubjectRepository {

        private final Map<UUID, Subject> subjects = new LinkedHashMap<>();
        private final List<PersonalRecordRow> records = new ArrayList<>();

        public FakeSubjectRepository() {
            super(null);
        }

        @Override
        public void insertSubject(UUID id, String externalRef, String keyName) {
            subjects.put(id, new Subject(id, externalRef, keyName, SubjectStatus.ACTIVE, Instant.now(), null));
        }

        @Override
        public Optional<Subject> findById(UUID id) {
            return Optional.ofNullable(subjects.get(id));
        }

        @Override
        public List<Subject> findAllById(java.util.Collection<UUID> ids) {
            return subjects.values().stream().filter(s -> ids.contains(s.id())).toList();
        }

        @Override
        public Optional<Subject> findByExternalRef(String externalRef) {
            return subjects.values().stream().filter(s -> s.externalRef().equals(externalRef)).findFirst();
        }

        @Override
        public List<Subject> findAll() {
            return List.copyOf(subjects.values());
        }

        @Override
        public void markShredded(UUID id, Instant at) {
            Subject s = subjects.get(id);
            subjects.put(id, new Subject(s.id(), s.externalRef(), s.keyName(), SubjectStatus.SHREDDED, s.createdAt(), at));
        }

        @Override
        public void insertRecord(PersonalRecordRow row) {
            records.add(new PersonalRecordRow(row.id(), row.subjectId(), row.field(), row.purpose(),
                    row.wrappedDek(), row.ciphertext(), Instant.now()));
        }

        @Override
        public List<PersonalRecordRow> findRecords(UUID subjectId) {
            return records.stream().filter(r -> r.subjectId().equals(subjectId)).toList();
        }
    }

    /** Seeded with the same stores as V2__lineage.sql and V4__vector_backups.sql. */
    public static class FakeStoreRepository extends StoreRepository {

        private final Map<String, DataStore> stores = new LinkedHashMap<>();

        public FakeStoreRepository() {
            super(null);
            add("postgres.personal_record", "database", ErasureMethod.CRYPTO_SHRED);
            add("backups.postgres", "backup", ErasureMethod.CRYPTO_SHRED);
            add("chat.transcripts", "database", ErasureMethod.DELETE);
            add("qdrant.support_chunks", "vector-db", ErasureMethod.PURGE_VECTOR);
            add("agent.memory", "agent-memory", ErasureMethod.DELETE);
            add("agent.summaries", "llm-output", ErasureMethod.REDACT);
            add("cache.answers", "cache", ErasureMethod.DELETE);
            add("logs.llm_traces", "logs", ErasureMethod.REDACT);
            add("backups.qdrant", "backup", ErasureMethod.DELETE);
            add("forgetops.evidence", "database", ErasureMethod.CRYPTO_SHRED);
            add("billing.invoices", "database", ErasureMethod.DELETE);
            add("marketing.audience", "database", ErasureMethod.DELETE);
            add("returns.requests", "database", ErasureMethod.DELETE);
            add("ml.training_set", "database", ErasureMethod.DELETE);
            add("ml.intent_model", "ml-model", ErasureMethod.RETRAIN);
        }

        private void add(String name, String kind, ErasureMethod method) {
            stores.put(name, new DataStore(name, kind, method, name));
        }

        @Override
        public List<DataStore> findAll() {
            return List.copyOf(stores.values());
        }

        @Override
        public DataStore registerIfAbsent(String name, String kind, ErasureMethod method, String description) {
            return stores.computeIfAbsent(name, n -> new DataStore(n, kind, method, description));
        }

        @Override
        public Optional<DataStore> find(String name) {
            return Optional.ofNullable(stores.get(name));
        }
    }

    /** Day 10: legal holds in memory. */
    public static class FakeLegalHoldRepository extends LegalHoldRepository {

        private final Map<UUID, LegalHold> holds = new LinkedHashMap<>();

        public FakeLegalHoldRepository() {
            super(null);
        }

        @Override
        public void insert(LegalHold h) {
            holds.put(h.id(), h);
        }

        @Override
        public Optional<LegalHold> find(UUID id) {
            return Optional.ofNullable(holds.get(id));
        }

        @Override
        public List<LegalHold> findBySubject(UUID subjectId) {
            return holds.values().stream().filter(h -> h.subjectId().equals(subjectId)).toList();
        }

        @Override
        public int release(UUID id, String by, Instant at) {
            LegalHold h = holds.get(id);
            if (h == null || !h.active()) {
                return 0;
            }
            holds.put(id, new LegalHold(h.id(), h.subjectId(), h.stores(), h.caseRef(), h.reason(), h.placedBy(),
                    h.placedAt(), by, at));
            return 1;
        }
    }

    /** The real policy file from src/main/resources, parsed and validated like at startup. */
    public static Policy policy() {
        try (var in = Fakes.class.getClassLoader().getResourceAsStream("policy/erasure-policy.yml")) {
            return PolicyLoader.parse(new String(java.util.Objects.requireNonNull(in).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Counsel with the real policy and in-memory holds; events (HoldsChanged) are collected in the list. */
    public static Counsel counsel(LineageService lineage, SubjectService subjects, StoreRepository stores,
                                  FakeLegalHoldRepository holds, List<Object> events) {
        return new Counsel(policy(), lineage, new LegalHoldService(holds, subjects, stores, events::add));
    }

    /** Counsel with no holds, for tests that don't care about them. */
    public static Counsel counsel(LineageService lineage, SubjectService subjects, StoreRepository stores) {
        return counsel(lineage, subjects, stores, new FakeLegalHoldRepository(), new ArrayList<>());
    }

    public static class FakePassportRepository extends PassportRepository {

        private final Map<UUID, Passport> passports = new LinkedHashMap<>();
        private final FakeStoreRepository stores;

        public FakePassportRepository(FakeStoreRepository stores) {
            super(null);
            this.stores = stores;
        }

        @Override
        public void insert(Passport p) {
            passports.put(p.id(), new Passport(p.id(), p.subjectId(), p.store(), p.locator(), p.purpose(),
                    p.kind(), p.status(), List.copyOf(p.derivedFrom()), Instant.now(), null));
        }

        @Override
        public Optional<Passport> findById(UUID id) {
            return Optional.ofNullable(passports.get(id));
        }

        @Override
        public List<Passport> findAllById(Collection<UUID> ids) {
            return ids.stream().map(passports::get).filter(p -> p != null).toList();
        }

        @Override
        public List<Passport> findBySubject(UUID subjectId) {
            return passports.values().stream().filter(p -> p.subjectId().equals(subjectId)).toList();
        }

        @Override
        public List<Passport> findByCopy(String store, String locator) {
            return passports.values().stream()
                    .filter(p -> p.store().equals(store) && p.locator().equals(locator)).toList();
        }

        @Override
        public boolean liveCopyExists(UUID subjectId, String store, String locator) {
            return passports.values().stream().anyMatch(p ->
                    p.isLive() && p.subjectId().equals(subjectId) && p.store().equals(store) && p.locator().equals(locator));
        }

        /** Breadth-first walk: the same answer the recursive SQL gives. */
        @Override
        public Map<Passport, Integer> descendants(UUID rootId) {
            Map<Passport, Integer> found = new LinkedHashMap<>();
            Deque<Map.Entry<UUID, Integer>> queue = new ArrayDeque<>();
            queue.add(Map.entry(rootId, 0));
            while (!queue.isEmpty()) {
                Map.Entry<UUID, Integer> current = queue.poll();
                for (Passport child : passports.values()) {
                    if (child.derivedFrom().contains(current.getKey()) && !found.containsKey(child)) {
                        found.put(child, current.getValue() + 1);
                        queue.add(Map.entry(child.id(), current.getValue() + 1));
                    }
                }
            }
            return found;
        }

        @Override
        public int neutralizeCryptoShredded(UUID subjectId) {
            int changed = 0;
            for (Passport p : List.copyOf(passports.values())) {
                boolean shreddable = stores.find(p.store())
                        .map(s -> s.erasureMethod() == ErasureMethod.CRYPTO_SHRED).orElse(false);
                if (p.subjectId().equals(subjectId) && p.isLive() && shreddable) {
                    passports.put(p.id(), new Passport(p.id(), p.subjectId(), p.store(), p.locator(), p.purpose(),
                            p.kind(), PassportStatus.NEUTRALIZED, p.derivedFrom(), p.createdAt(), Instant.now()));
                    changed++;
                }
            }
            return changed;
        }

        @Override
        public List<Passport> findLive(UUID subjectId, String store) {
            return passports.values().stream()
                    .filter(p -> p.subjectId().equals(subjectId) && p.store().equals(store) && p.isLive()).toList();
        }

        @Override
        public void markLive(UUID id) {
            Passport p = passports.get(id);
            if (p != null && p.status() != PassportStatus.LIVE) {
                passports.put(id, withStatus(p, PassportStatus.LIVE));
            }
        }

        @Override
        public int markErased(Collection<UUID> ids) {
            int changed = 0;
            for (UUID id : ids) {
                Passport p = passports.get(id);
                if (p != null && p.status() != PassportStatus.ERASED) {
                    passports.put(id, withStatus(p, PassportStatus.ERASED));
                    changed++;
                }
            }
            return changed;
        }

        @Override
        public int markErasedCopies(String store, Collection<String> locators) {
            List<UUID> ids = passports.values().stream()
                    .filter(p -> p.store().equals(store) && locators.contains(p.locator()))
                    .map(Passport::id).toList();
            return markErased(ids);
        }

        private static Passport withStatus(Passport p, PassportStatus status) {
            return new Passport(p.id(), p.subjectId(), p.store(), p.locator(), p.purpose(),
                    p.kind(), status, p.derivedFrom(), p.createdAt(), Instant.now());
        }

        @Override
        public int countLive(UUID subjectId) {
            return (int) passports.values().stream().filter(p -> p.subjectId().equals(subjectId) && p.isLive()).count();
        }
    }

    /** tracer_evidence in a list. */
    public static class FakeEvidenceRepository extends EvidenceRepository {

        public final List<EvidenceRow> rows = new ArrayList<>();

        public FakeEvidenceRepository() {
            super(null);
        }

        @Override
        public void insert(EvidenceRow row) {
            rows.add(row);
        }

        @Override
        public List<EvidenceRow> findBySubject(UUID subjectId) {
            return rows.stream().filter(r -> r.subjectId().equals(subjectId)).toList();
        }
    }

    /** Day 12: attack reports in a list. */
    public static class FakeAttackRepository extends AttackRepository {

        public final List<AttackReport> saved = new ArrayList<>();

        public FakeAttackRepository() {
            super(null);
        }

        @Override
        public void save(AttackReport report) {
            saved.add(report);
        }

        @Override
        public List<AttackReport> findBySubject(UUID subjectId) {
            List<AttackReport> mine = new ArrayList<>(saved.stream().filter(r -> r.subjectId().equals(subjectId)).toList());
            java.util.Collections.reverse(mine);       // newest first
            return mine;
        }
    }

    /** Day 13: certificates in a list, one per run. */
    public static class FakeCertificateRepository extends CertificateRepository {

        public final List<Certificate> saved = new ArrayList<>();

        public FakeCertificateRepository() {
            super(null);
        }

        @Override
        public boolean insert(Certificate c) {
            return findByRun(c.runId()).isEmpty() && saved.add(c);
        }

        @Override
        public Optional<Certificate> findByRun(String runId) {
            return saved.stream().filter(c -> c.runId().equals(runId)).findFirst();
        }

        @Override
        public Optional<Certificate> find(UUID id) {
            return saved.stream().filter(c -> c.id().equals(id)).findFirst();
        }

        @Override
        public void sign(UUID id, String signature, String keyId) {
            saved.replaceAll(c -> !c.id().equals(id) || c.signature() != null ? c : new Certificate(c.id(), c.subjectId(),
                    c.workflowId(), c.runId(), c.score(), c.grade(), c.body(), c.bodySha256(), signature, keyId, c.issuedAt()));
        }

        @Override
        public List<UUID> unsigned() {
            return saved.stream().filter(c -> c.signature() == null).map(Certificate::id).toList();
        }

        @Override
        public List<Certificate> all() {
            return List.copyOf(saved);
        }

        @Override
        public List<Certificate> findBySubject(UUID subjectId) {
            return saved.stream().filter(c -> c.subjectId().equals(subjectId)).toList().reversed();
        }
    }

    /** Day 14: the log in lists (public, so tests can tamper with it like an attacker with database access). */
    public static class FakeNotaryRepository extends NotaryRepository {

        public final List<NotaryKey> keys = new ArrayList<>();
        public final List<LogEntry> entries = new ArrayList<>();
        public final List<TreeHead> heads = new ArrayList<>();

        public FakeNotaryRepository() {
            super(null, null);
        }

        @Override
        public synchronized <T> T exclusively(java.util.function.Supplier<T> work) {
            return work.get();
        }

        @Override
        public void saveKey(NotaryKey k) {
            if (keys.stream().noneMatch(x -> x.keyId().equals(k.keyId()))) {
                keys.add(k);
            }
        }

        @Override
        public List<NotaryKey> keys() {
            return List.copyOf(keys);
        }

        @Override
        public void append(LogEntry e) {
            entries.add(e);
        }

        @Override
        public List<LogEntry> entries() {
            return List.copyOf(entries);
        }

        @Override
        public void saveHead(TreeHead h) {
            heads.add(h);
        }

        @Override
        public List<TreeHead> heads() {
            return List.copyOf(heads);
        }
    }

    /** golden_result in a map. */
    public static class FakeGoldenRepository extends GoldenRepository {

        private final Map<String, Map<String, Stored>> rows = new LinkedHashMap<>();

        public FakeGoldenRepository() {
            super(null);
        }

        @Override
        public void save(String suite, String label, Result r) {
            rows.computeIfAbsent(suite + "/" + label, k -> new LinkedHashMap<>())
                    .put(r.id(), new Stored(r.evidenceSha256(), r.answerSha256(), r.repeatable(), r.missing()));
        }

        @Override
        public Map<String, Stored> find(String suite, String label) {
            return rows.getOrDefault(suite + "/" + label, Map.of());
        }
    }
}
