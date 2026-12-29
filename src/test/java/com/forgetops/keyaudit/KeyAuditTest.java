package com.forgetops.keyaudit;

import com.forgetops.keyaudit.KeyIncident.Kind;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectService;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 20: a restored backup must not undo a promise. */
class KeyAuditTest {

    private final InMemoryKeyVault vault = new InMemoryKeyVault() {
        @Override
        public void destroyKey(String keyName) {
            if (!stuck) {
                super.destroyKey(keyName);
            }
        }

        @Override
        public Set<String> keyNames(String prefix) {
            if (down) {
                throw new IllegalStateException("vault is sealed");
            }
            return super.keyNames(prefix);
        }
    };
    private boolean stuck;
    private boolean down;
    private final FakeIncidents incidents = new FakeIncidents();
    private SubjectService subjects;
    private KeyAudit audit;
    private UUID priya;
    private UUID rahul;

    @BeforeEach
    void setUp() {
        FakeStoreRepository stores = new FakeStoreRepository();
        FakeSubjectRepository repository = new FakeSubjectRepository();
        subjects = new SubjectService(repository, vault, new LineageService(new FakePassportRepository(stores), stores, repository));
        audit = new KeyAudit(subjects, vault, incidents);
        priya = subjects.register("cust-priya").id();
        rahul = subjects.register("cust-rahul").id();
        subjects.addRecord(priya, "phone", "+91 98765 43210", "support");
        subjects.addRecord(rahul, "phone", "+91 90000 11111", "support");
    }

    @Test
    void afterAnOrdinaryErasureEverythingAgrees() {
        subjects.shred(priya);

        KeyAudit.Report report = audit.run();

        assertThat(report.ok()).isTrue();
        assertThat(report.people()).isEqualTo(2);
        assertThat(report.keys()).isEqualTo(1);
        assertThat(incidents.open).isEmpty();
        assertThat(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(report)).contains("\"ok\":true");
    }

    @Test
    void aKeyThatABackupBroughtBackIsDestroyedAgain() {
        subjects.shred(priya);
        vault.createKey("subject-" + priya);                                  // what restoring a backup looks like

        KeyAudit.Report report = audit.run();

        assertThat(report.destroyedAgain()).containsExactly(priya);
        assertThat(report.ok()).isFalse();                                    // it was fixed, but somebody must know
        assertThat(vault.keyExists("subject-" + priya)).isFalse();
        assertThat(vault.keyExists("subject-" + rahul)).isTrue();
        assertThat(incidents.log).containsExactly("open RESURRECTED " + priya, "resolve RESURRECTED " + priya);
        assertThat(audit.run().ok()).isTrue();
    }

    @Test
    void aKeyThatCannotBeDestroyedAgainStaysAnOpenIncident() {
        subjects.shred(priya);
        vault.createKey("subject-" + priya);
        stuck = true;

        assertThat(audit.run().stillThere()).containsExactly(priya);
        assertThat(audit.run().stillThere()).containsExactly(priya);

        assertThat(incidents.open).containsOnlyKeys("RESURRECTED " + priya);
    }

    /** Between the restore and the next audit, nobody gets to read her through the app either. */
    @Test
    void aForgottenPersonStaysUnreadableEvenWhileHerKeyIsBack() {
        assertThat(subjects.readRecords(priya)).allMatch(r -> r.readable());
        subjects.shred(priya);
        vault.createKey("subject-" + priya);

        assertThat(subjects.readRecords(priya)).hasSize(1).noneMatch(r -> r.readable());
        assertThat(subjects.readRecords(rahul)).allMatch(r -> r.readable());
    }

    @Test
    void aLostKeyIsReportedOnceAndClosedWhenItComesBack() {
        vault.destroyKey("subject-" + rahul);

        assertThat(audit.run().lost()).containsExactly(rahul);
        assertThat(audit.run().lost()).containsExactly(rahul);
        assertThat(incidents.log).containsExactly("open LOST " + rahul);

        vault.createKey("subject-" + rahul);                                  // the right backup
        assertThat(audit.run().ok()).isTrue();
        assertThat(incidents.open).isEmpty();
    }

    @Test
    void keysOfNobodyAreCountedAndLeftAlone() {
        vault.createKey("subject-" + UUID.randomUUID());
        vault.createKey("forgetops-notary");

        KeyAudit.Report report = audit.run();

        assertThat(report.strangers()).isEqualTo(1);
        assertThat(report.ok()).isTrue();
        assertThat(vault.keyExists("forgetops-notary")).isTrue();
    }

    /** "I can't ask the vault" is not "all keys are gone". */
    @Test
    void aVaultThatDoesNotAnswerIsNoReasonToPanic() {
        down = true;

        assertThatThrownBy(() -> audit.run()).hasMessage("vault is sealed");
        assertThat(incidents.log).isEmpty();
    }

    private static final class FakeIncidents extends KeyIncidentRepository {
        private final Map<String, UUID> open = new HashMap<>();
        private final List<String> log = new ArrayList<>();

        private FakeIncidents() {
            super(null);
        }

        @Override
        public boolean open(Kind kind, UUID subjectId, String note) {
            boolean fresh = open.putIfAbsent(kind + " " + subjectId, subjectId) == null;
            if (fresh) {
                log.add("open " + kind + " " + subjectId);
            }
            return fresh;
        }

        @Override
        public int resolve(Kind kind, UUID subjectId) {
            log.add("resolve " + kind + " " + subjectId);
            return open.remove(kind + " " + subjectId) == null ? 0 : 1;
        }

        @Override
        public List<UUID> openSubjects(Kind kind) {
            return open.entrySet().stream().filter(e -> e.getKey().startsWith(kind.name())).map(Map.Entry::getValue).toList();
        }
    }
}
