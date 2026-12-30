package com.forgetops.surgeon;

import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.ErasureModel.StepScope;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.SurgeonEraser.Surgery;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The surgeon on a tiny chat store:
 *   msg:p1   Priya's own message                 (only Priya)
 *   msg:r1   Rahul's own message                 (only Rahul)
 *   msg:r2   the agent's reply to Rahul, which used Priya's message as context (Rahul + Priya)
 */
class SurgeonEraserTest {

    private static final String CHAT = "chat.transcripts";
    private static final String PRIYA_TEXT = "I am Priya, call me on +91 98765 43210";

    private LineageService lineage;
    private MapConnector chat;
    private NeedleFinder needles;
    private UUID priya;
    private UUID rahul;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjectRepo = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjectRepo);
        SubjectService subjects = new SubjectService(subjectRepo, new InMemoryKeyVault(), lineage);
        chat = new MapConnector(CHAT);
        needles = new NeedleFinder(subjects, lineage, List.of(chat));

        priya = subjects.register("cust-priya").id();
        rahul = subjects.register("cust-rahul").id();
        Passport p1 = lineage.recordOriginal(priya, CHAT, "msg:p1", "support");
        Passport r1 = lineage.recordOriginal(rahul, CHAT, "msg:r1", "support");
        lineage.derive(CHAT, "msg:r2", "support", List.of(r1.id(), p1.id()));
        chat.copies.put("msg:p1", PRIYA_TEXT);
        chat.copies.put("msg:r1", "Rahul from Pune: where is my refund?");
        chat.copies.put("msg:r2", "Rahul, like the customer who wrote '" + PRIYA_TEXT + "', you get a refund soon.");
    }

    @Test
    void deletesWhatOnlySheIsInAndCutsHerOutOfWhatIsShared() {
        EraseOutcome outcome = eraser(Surgery.DELETE_OR_REDACT, chat).erase(priya);

        assertThat(outcome.copiesErased()).isEqualTo(2);
        assertThat(chat.copies).containsOnlyKeys("msg:r1", "msg:r2");                 // her message is gone
        assertThat(chat.copies.get("msg:r2"))
                .isEqualTo("Rahul, like the customer who wrote '[forgotten]', you get a refund soon.");
        assertThat(lineage.liveCopies(priya, CHAT)).isEmpty();
        assertThat(lineage.liveCopies(rahul, CHAT)).hasSize(2);                       // his reply is still his
    }

    @Test
    void aSharedCopyIsOnlyMarkedErasedAfterCheckingNothingOfHersIsLeft() {
        chat.brokenRedaction = true;   // e.g. a bug in the company's connector

        assertThatThrownBy(() -> eraser(Surgery.DELETE_OR_REDACT, chat).erase(priya))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("still inside a shared copy");
        assertThat(lineage.liveCopies(priya, CHAT)).hasSize(2);   // no false ERASED, Temporal will retry
    }

    @Test
    void deleteAllRemovesSharedCopiesTooAndTheyAreErasedForEveryone() {
        EraseOutcome outcome = eraser(Surgery.DELETE_ALL, chat).erase(priya);

        assertThat(outcome.detail()).contains("1 of them shared");
        assertThat(chat.copies).containsOnlyKeys("msg:r1");
        assertThat(lineage.liveCopies(rahul, CHAT)).extracting(Passport::locator).containsExactly("msg:r1");
    }

    @Test
    void theSecondRunFindsNothingToDo() {
        SurgeonEraser eraser = eraser(Surgery.DELETE_OR_REDACT, chat);
        eraser.erase(priya);
        Map<String, String> after = Map.copyOf(chat.copies);

        EraseOutcome again = eraser.erase(priya);

        assertThat(again.alreadyDone()).isTrue();
        assertThat(chat.copies).isEqualTo(after);
    }

    /** Day 10: "stop using it for X" erases only the copies made for X, and never touches a frozen store. */
    @Test
    void aScopedRunErasesOnlyTheWithdrawnPurposeAndRefusesAFrozenStore() {
        lineage.recordOriginal(priya, CHAT, "msg:p2", "marketing");
        chat.copies.put("msg:p2", "Priya replied STOP to the Diwali offer");
        SurgeonEraser eraser = eraser(Surgery.DELETE_OR_REDACT, chat);

        EraseOutcome outcome = eraser.erase(priya, new StepScope(List.of("marketing"), List.of()));

        assertThat(outcome.copiesErased()).isEqualTo(1);
        assertThat(chat.copies).containsKeys("msg:p1", "msg:r1", "msg:r2").doesNotContainKey("msg:p2");
        assertThat(lineage.liveCopies(priya, CHAT)).extracting(Passport::purpose).containsOnly("support");
        assertThat(eraser.erase(priya, new StepScope(List.of("marketing"), List.of())).alreadyDone()).isTrue();
        assertThatThrownBy(() -> eraser.erase(priya, new StepScope(null, List.of(CHAT))))
                .hasMessageContaining("legal hold");
        assertThat(chat.copies).containsKey("msg:p1");
    }

    private SurgeonEraser eraser(Surgery surgery, CopyConnector connector) {
        return new SurgeonEraser("ERASE_CHAT", 50, "test", surgery, connector, lineage, needles);
    }

    @Test
    void theLyingEraserChaosSwitchOnlyWrapsTheStoreItNamesAndLiesOnce() {
        MapConnector memory = new MapConnector("agent.memory");
        memory.copies.put("fact:1", "Customer phone +91 98765 43210");
        MapConnector chat = new MapConnector("chat.transcripts");

        SurgeonConfig chaos = new SurgeonConfig("agent.memory");
        CopyConnector lying = chaos.armed(memory);
        assertThat(lying).isInstanceOf(LyingConnector.class);
        assertThat(chaos.armed(chat)).isSameAs(chat);
        assertThat(new SurgeonConfig().armed(memory)).isSameAs(memory);

        assertThat(lying.delete(List.of("fact:1"))).isEqualTo(1);             // it says it deleted...
        assertThat(memory.copies).containsKey("fact:1");                      // ...and didn't
        assertThat(lying.read(List.of("fact:1"))).isEmpty();                  // ...and hides it, too
        lying.delete(List.of("fact:1"));                                      // the repair's delete is real
        assertThat(memory.copies).doesNotContainKey("fact:1");
    }

    /** Day 23: found by the canary. "I deleted 1" is a claim, not a fact. */
    @Test
    void aDeleteThatDoesNothingIsNoticedAndNothingIsMarkedErased() {
        MapConnector claims = new MapConnector(CHAT) {
            @Override
            public int delete(Collection<String> locators) {
                return locators.size();
            }
        };
        claims.copies.putAll(chat.copies);
        for (Surgery surgery : List.of(Surgery.DELETE_ALL, Surgery.DELETE_OR_REDACT)) {
            assertThatThrownBy(() -> eraser(surgery, claims).erase(priya)).hasMessageContaining("still in " + CHAT);
            assertThat(lineage.liveCopies(priya, CHAT)).extracting(Passport::locator).contains("msg:p1");
        }
    }

    /** A store that is just a map: locator -> text. */
    static class MapConnector implements CopyConnector {
        final String store;
        final Map<String, String> copies = new LinkedHashMap<>();
        boolean brokenRedaction;

        MapConnector(String store) {
            this.store = store;
        }

        @Override
        public String store() {
            return store;
        }

        @Override
        public Map<String, String> scanAll() {
            return new LinkedHashMap<>(copies);
        }

        @Override
        public Map<String, String> read(Collection<String> locators) {
            Map<String, String> out = new LinkedHashMap<>();
            locators.forEach(l -> {
                if (copies.containsKey(l)) {
                    out.put(l, copies.get(l));
                }
            });
            return out;
        }

        @Override
        public int delete(Collection<String> locators) {
            int before = copies.size();
            copies.keySet().removeAll(locators);
            return before - copies.size();
        }

        @Override
        public int redact(Collection<String> locators, Collection<String> needles) {
            if (brokenRedaction) {
                return 0;
            }
            int changed = 0;
            for (String l : locators) {
                String text = copies.get(l);
                if (text != null) {
                    String cleaned = Redaction.redact(text, needles);
                    if (!cleaned.equals(text)) {
                        copies.put(l, cleaned);
                        changed++;
                    }
                }
            }
            return changed;
        }
    }
}
