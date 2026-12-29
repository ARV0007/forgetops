package com.forgetops.unlearn;

import com.forgetops.adversary.AdversaryModel.Membership;
import com.forgetops.adversary.MembershipInference.Outcome;
import com.forgetops.adversary.ModelMembership;
import com.forgetops.cartographer.LeadSource.Lead;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.InProcessForgetOpsClient;
import com.forgetops.company.IntentModelRepository;
import com.forgetops.company.IntentModelService;
import com.forgetops.company.IntentModelService.TrainResult;
import com.forgetops.company.TrainingSetConnector;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.ErasureModel.StepScope;
import com.forgetops.saga.StoreEraser;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.surgeon.NeedleFinder.Needle;
import com.forgetops.surgeon.SurgeonConfig;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import com.forgetops.unlearn.SisaClassifier.Checkpoint;
import com.forgetops.unlearn.SisaClassifier.Example;
import com.forgetops.unlearn.SisaClassifier.Training;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 16: exact unlearning, from the maths to the erase steps. */
class UnlearningTest {

    private static final String HERS = "Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210.";
    private static final String HIS = "Hi, I am Rahul Verma. My refund for order 6610 has not reached my account yet.";

    private final FakeCompanyRepository company = new FakeCompanyRepository();
    private final FakeModelRepository repo = new FakeModelRepository();
    private LineageService lineage;
    private IntentModelService model;
    private NeedleFinder needles;
    private StoreEraser deleteRows;
    private UUID priya;
    private UUID rahul;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjectRepo = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjectRepo);
        SubjectService subjects = new SubjectService(subjectRepo, new InMemoryKeyVault(), lineage);
        var client = new InProcessForgetOpsClient(subjectRepo, subjects, lineage);
        model = new IntentModelService(company, repo, client, "a-pepper-for-tests");
        List<CopyConnector> connectors = List.of(new TrainingSetConnector(repo, model));
        needles = new NeedleFinder(subjects, lineage, connectors);
        deleteRows = new SurgeonConfig().deleteTrainingRows(connectors, lineage, needles);
        priya = client.ensureSubject("cust-priya");
        rahul = client.ensureSubject("cust-rahul");
        say(client.registerOriginal(priya, "chat.transcripts", "msg:p", "support"), "cust-priya", HERS);
        say(client.registerOriginal(rahul, "chat.transcripts", "msg:r", "support"), "cust-rahul", HIS);
    }

    // ---------------------------------------------------------------- the engine

    @Test
    void resumingFromACheckpointEqualsTrainingFromScratchBitForBit() {
        List<Example> all = examples(60);
        for (int gone = 0; gone < 60; gone += 7) {
            Example out = all.get(gone);
            List<Example> rest = all.stream().filter(e -> !e.equals(out)).toList();
            List<Checkpoint> before = SisaClassifier.train(out.shard(), all, null, 3).checkpoints();
            Checkpoint valid = SisaClassifier.lastValid(out.shard(), before, rest);

            assertThat(valid == null ? 0 : valid.slice()).isEqualTo(out.slice() - 1);       // the last one without it
            Training resumed = SisaClassifier.train(out.shard(), rest, valid, 3);
            Training scratch = SisaClassifier.train(out.shard(), rest, null, 3);
            assertThat(resumed.checkpoints().getLast().weightsSha256())
                    .isEqualTo(scratch.checkpoints().getLast().weightsSha256())
                    .isNotEqualTo(before.getLast().weightsSha256());
            assertThat(resumed.visits()).isLessThanOrEqualTo(scratch.visits());
            for (int shard = 0; shard < SisaClassifier.SHARDS; shard++) {                    // isolated
                List<Checkpoint> c = SisaClassifier.train(shard, all, null, 3).checkpoints();
                Checkpoint v = SisaClassifier.lastValid(shard, c, rest);
                assertThat(v != null && v.slice() == SisaClassifier.SLICES).isEqualTo(shard != out.shard());
            }
        }
    }

    @Test
    void weightsSurviveStorageBitForBit() {
        Checkpoint c = SisaClassifier.train(0, examples(40), null, 3).checkpoints().getLast();
        assertThat(SisaClassifier.toBytes(SisaClassifier.fromBytes(SisaClassifier.toBytes(c.weights()))))
                .isEqualTo(SisaClassifier.toBytes(c.weights()));
        // Known answer: the same bytes on every machine (Intel, Apple Silicon), or "exact" would mean nothing.
        assertThat(c.weightsSha256()).isEqualTo(KNOWN);
    }

    private static final String KNOWN = "e782813b9c6b2acdcaa1b8a9927801625e1a259a23cb87fa67698420947ed4ac";

    // ---------------------------------------------------------------- the company's model

    @Test
    void trainingCopiesMessagesOnceAndGivesPassportsToRowsAndWeights() {
        TrainResult first = model.train();
        assertThat(first.copied()).isEqualTo(2);
        assertThat(model.classify("The trousers are the wrong size")).containsEntry("label", "SIZE");
        assertThat(model.classify("I want my refund now")).containsEntry("label", "REFUND");
        for (UUID person : List.of(priya, rahul)) {
            assertThat(lineage.liveCopies(person, IntentModelService.STORE_TRAINING)).hasSize(1);
            assertThat(lineage.liveCopies(person, IntentModelService.STORE_MODEL)).hasSize(1);
        }
        assertThat(model.view().shards()).hasSize(SisaClassifier.SHARDS).allMatch(IntentModelService.ShardView::matchesData);

        TrainResult again = model.train();
        assertThat(again.copied()).isZero();
        assertThat(again.visits()).isZero();                       // nothing changed, nothing retrained
    }

    @Test
    void deletingHerRowsIsNotEnoughAndTheMembershipTestProvesIt() {
        model.train();
        assertThat(verdict(priya)).isEqualTo(Membership.MEMBER);
        String before = weights(shardOf("cust-priya"));

        deleteRows.erase(priya);
        assertThat(repo.rows).extracting(IntentModelRepository.TrainingRow::customerRef).containsExactly("cust-rahul");
        assertThat(weights(shardOf("cust-priya"))).isEqualTo(before);      // the dataset forgot her, the model didn't
        assertThat(verdict(priya)).isEqualTo(Membership.MEMBER);
        assertThat(model.view().shards()).filteredOn(s -> !s.matchesData()).hasSize(1);

        Map<Integer, String> others = otherShards("cust-priya");
        EraseOutcome out = new UnlearnModelStep(model, lineage, false).erase(priya);
        assertThat(out.detail()).contains("Retrained shard(s) [" + shardOf("cust-priya") + "]").contains("bit for bit");
        assertThat(verdict(priya)).isEqualTo(Membership.NOT_A_MEMBER);
        assertThat(otherShards("cust-priya")).isEqualTo(others);           // the other shards were not touched
        assertThat(lineage.liveCopies(priya, IntentModelService.STORE_MODEL)).isEmpty();
        assertThat(lineage.liveCopies(rahul, IntentModelService.STORE_MODEL)).hasSize(1);
        assertThat(verdict(rahul)).isEqualTo(Membership.MEMBER);           // he is still a customer
        assertThat(new UnlearnModelStep(model, lineage, false).erase(priya).alreadyDone()).isTrue();
    }

    @Test
    void theModelWithoutHerIsTheModelThatNeverKnewHer() {
        model.train();
        deleteRows.erase(priya);
        new UnlearnModelStep(model, lineage, false).erase(priya);
        List<String> unlearned = repo.checkpoints.values().stream().map(Checkpoint::weightsSha256).toList();

        // Another world, in which she never wrote: the same rows, trained once.
        FakeModelRepository other = new FakeModelRepository();
        other.rows.addAll(repo.rows);
        new IntentModelService(new FakeCompanyRepository(), other, null, "a-pepper-for-tests").train();
        assertThat(other.checkpoints.values().stream().map(Checkpoint::weightsSha256).toList()).isEqualTo(unlearned);
    }

    /**
     * Day 19: Rahul's rows are gone, his retraining runs a moment later. A word he shares with Priya looks like
     * hers alone for that moment. Looking twice tells the two cases apart.
     */
    @Test
    void someoneElsesUnfinishedRetrainingIsNoAlarmButARealLeftoverIs() {
        int[] looks = {0};
        int[] cleanFromLook = {3};
        com.forgetops.unlearn.TrainedModel busy = new com.forgetops.unlearn.TrainedModel() {
            @Override public String store() { return IntentModelService.STORE_MODEL; }
            @Override public String trainingStore() { return IntentModelService.STORE_TRAINING; }
            @Override public Unlearned unlearn() { throw new AssertionError("the Adversary only looks"); }
            @Override public boolean trained() { return true; }
            @Override public int labelOf(String text) { return 0; }
            @Override public double confidence(String text, int label) { return 0.5; }
            @Override public Traces traces(String customerRef, String message) {
                return new Traces(1, ++looks[0] >= cleanFromLook[0] ? Set.of() : Set.of(2));
            }
        };
        ModelMembership test = new ModelMembership(List.of(busy));

        assertThat(test.test("cust-priya", List.of(message("Kapoor")), Set.of()).results())
                .extracting(r -> r.verdict()).containsExactly(Membership.NOT_A_MEMBER);
        assertThat(looks[0]).isEqualTo(3);

        cleanFromLook[0] = Integer.MAX_VALUE;
        assertThat(test.test("cust-priya", List.of(message("Kapoor")), Set.of()).results())
                .extracting(r -> r.verdict()).containsExactly(Membership.MEMBER);
    }

    @Test
    void theTeamThatForgetsTheWeightsIsCaughtAndTheLeadNamesTheShard() {
        model.train();
        UnlearnModelStep careless = new UnlearnModelStep(model, lineage, true);
        deleteRows.erase(priya);
        assertThat(careless.erase(priya).detail()).isEqualTo("Model updated");
        assertThat(lineage.liveCopies(priya, IntentModelService.STORE_MODEL)).isEmpty();     // the passport says ERASED

        Outcome found = membership(priya);
        assertThat(found.results()).extracting(r -> r.verdict()).containsExactly(Membership.MEMBER);
        assertThat(found.leads()).containsExactly(new Lead(IntentModelService.STORE_MODEL, "shard:" + shardOf("cust-priya")));

        lineage.adopt(priya, IntentModelService.STORE_MODEL, "shard:" + shardOf("cust-priya"), "unknown");
        careless.erase(priya);                                              // the bug strikes once; the repair is real
        assertThat(verdict(priya)).isEqualTo(Membership.NOT_A_MEMBER);
    }

    @Test
    void stoppingAiTrainingKeepsTheChatAndSurvivesTonightsTrainingRun() {
        model.train();
        StepScope onlyTraining = new StepScope(List.of("ai-training"), List.of());
        deleteRows.erase(priya, onlyTraining);
        new UnlearnModelStep(model, lineage, false).erase(priya, onlyTraining);

        assertThat(lineage.liveCopies(priya, "chat.transcripts")).hasSize(1);
        TrainResult tonight = model.train();                                // her message is still in the chat history
        assertThat(tonight.copied()).isZero();
        assertThat(tonight.optedOut()).isEqualTo(1);
        assertThat(verdict(priya)).isEqualTo(Membership.NOT_A_MEMBER);
        assertThat(repo.optOuts).allMatch(f -> f.matches("[0-9a-f]{64}"));  // no customer id is kept
    }

    @Test
    void aLegalHoldOnTheTrainingRowsFreezesTheModelToo() {
        model.train();
        UnlearnModelStep step = new UnlearnModelStep(model, lineage, false);
        assertThat(step.frozenBy()).contains(IntentModelService.STORE_TRAINING);
        assertThatThrownBy(() -> step.erase(priya, new StepScope(null, List.of(IntentModelService.STORE_TRAINING))))
                .hasMessageContaining("legal hold");
    }

    @Test
    void aSharedMessageWithoutAnythingOfHersCanNeitherConvictNorClear() {
        say(lineage.recordOriginal(priya, "chat.transcripts", "msg:p2", "support").id(), "cust-priya", "Where is my order?");
        say(lineage.recordOriginal(rahul, "chat.transcripts", "msg:r2", "support").id(), "cust-rahul", "Where is my order?");
        model.train();
        Outcome o = new ModelMembership(List.of(model)).test("cust-priya", List.of(message("Where is my order?")), Set.of());
        assertThat(o.results()).extracting(r -> r.verdict()).containsExactly(Membership.NOT_IDENTIFYING);
    }

    @Test
    void anUntrainedModelIsNotTested() {
        assertThat(membership(priya).results()).isEmpty();
        assertThat(new UnlearnModelStep(model, lineage, false).erase(priya).alreadyDone()).isTrue();
    }

    // ---------------------------------------------------------------- helpers

    private Membership verdict(UUID person) {
        return membership(person).results().getFirst().verdict();
    }

    private Outcome membership(UUID person) {
        boolean hers = person.equals(priya);
        return new ModelMembership(List.of(model)).test(hers ? "cust-priya" : "cust-rahul",
                List.of(message(hers ? HERS : HIS)), Set.of());
    }

    private static Needle message(String text) {
        return new Needle("message", text, NeedleFinder.Weight.UNIQUE);
    }

    private static int shardOf(String ref) {
        return SisaClassifier.shardOf(ref);
    }

    private String weights(int shard) {
        return repo.checkpoints.get(shard + "/" + SisaClassifier.SLICES).weightsSha256();
    }

    private Map<Integer, String> otherShards(String ref) {
        Map<Integer, String> out = new LinkedHashMap<>();
        for (int s = 0; s < SisaClassifier.SHARDS; s++) {
            if (s != shardOf(ref)) {
                out.put(s, weights(s));
            }
        }
        return out;
    }

    private void say(UUID passport, String ref, String text) {
        company.insertMessage(new ChatMessage(UUID.randomUUID(), "c", ref, "customer", text, List.of(passport), Instant.now()));
    }

    private static List<Example> examples(int n) {
        String[] words = {"refund", "size", "late", "blue", "kurta", "order", "please", "wrong", "money", "call"};
        List<Example> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String owner = "customer-" + i;
            out.add(new Example("row-%03d".formatted(i), owner, SisaClassifier.shardOf(owner), SisaClassifier.sliceOf(owner), i % 3,
                    words[i % 10] + " " + words[(i * 3 + 1) % 10] + " " + words[(i * 7 + 2) % 10] + " number" + i));
        }
        return out;
    }

    static class FakeModelRepository extends IntentModelRepository {
        final List<TrainingRow> rows = new ArrayList<>();
        final Map<String, Checkpoint> checkpoints = new java.util.TreeMap<>();
        final Set<String> optOuts = new HashSet<>();

        FakeModelRepository() {
            super(null, null);
        }

        @Override
        public <T> T exclusively(Supplier<T> work) {
            return work.get();
        }

        @Override
        public List<TrainingRow> rows() {
            return List.copyOf(rows);
        }

        @Override
        public void insert(TrainingRow r) {
            rows.add(r);
        }

        @Override
        public void updateText(UUID id, String text) {
            rows.replaceAll(r -> r.id().equals(id) ? new TrainingRow(r.id(), r.sourceMessage(), r.customerRef(), text,
                    r.label(), r.shard(), r.slice(), r.passportIds()) : r);
        }

        @Override
        public int delete(Collection<UUID> ids) {
            int before = rows.size();
            rows.removeIf(r -> ids.contains(r.id()));
            return before - rows.size();
        }

        @Override
        public void optOut(String fingerprint) {
            optOuts.add(fingerprint);
        }

        @Override
        public boolean optedOut(String fingerprint) {
            return optOuts.contains(fingerprint);
        }

        @Override
        public List<Checkpoint> checkpoints() {
            return List.copyOf(checkpoints.values());
        }

        @Override
        public void save(Checkpoint c) {
            checkpoints.put(c.shard() + "/" + c.slice(), c);
        }
    }
}
