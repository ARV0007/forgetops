package com.forgetops.erasure;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.TraceLog;
import com.forgetops.common.ClusterLock;
import com.forgetops.company.CompanyBackupService;
import com.forgetops.company.ForgetOpsClient;
import com.forgetops.company.InProcessForgetOpsClient;
import com.forgetops.company.SupportAgent;
import com.forgetops.erasure.VectorErasureService.Mode;
import com.forgetops.erasure.VectorErasureService.VectorErasureResult;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.LineageViews.Occupant;
import com.forgetops.subject.SubjectService;
import com.forgetops.testsupport.AiFakes.FakeChatModel;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.AiFakes.FakeEmbeddingModel;
import com.forgetops.testsupport.AiFakes.InMemoryVectorStore;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Soft delete vs purge, on the same realistic data the support agent produces. */
class VectorErasureServiceTest {

    private static final String CHUNKS = "qdrant.support_chunks";
    private static final String COLLECTION = "support_chunks";
    private static final String RAHUL_MSG = "Hello, this is Rahul from Pune. Where is my refund? My friend Priya (98765 43210) sent me.";
    private static final List<String> HER_DETAILS = List.of("98765 43210", "Priya");

    @TempDir
    Path tmp;

    private FakeSubjectRepository subjects;
    private FakePassportRepository passports;
    private LineageService lineage;
    private InMemoryVectorStore vectors;
    private VectorErasureService erasure;
    private String firstSnapshot;
    private UUID priya;

    @BeforeEach
    void setUp() {
        subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        passports = new FakePassportRepository(stores);
        lineage = new LineageService(passports, stores, subjects);
        SubjectService subjectService = new SubjectService(subjects, new InMemoryKeyVault(), lineage);
        ForgetOpsClient client = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        vectors = new InMemoryVectorStore();
        SupportAgent agent = new SupportAgent(new FakeChatModel(), new FakeEmbeddingModel(), vectors,
                new FakeCompanyRepository(), new TraceLog(tmp.resolve("t.jsonl")), client,
                new CompanyProperties("unused", 3));
        erasure = new VectorErasureService(vectors, lineage, new FakeEmbeddingModel());

        agent.handle("cust-priya", null, "Hi, I am Priya. Call me on +91 98765 43210. I live at 12 MG Road, Indore.");
        agent.handle("cust-priya", null, "Also, what is your return policy?");
        agent.handle("cust-rahul", null, RAHUL_MSG);
        firstSnapshot = new CompanyBackupService(vectors, client).backupVectors().snapshot();
        priya = subjects.findByExternalRef("cust-priya").orElseThrow().id();
    }

    @Test
    void softDeleteHidesPriyaFromTheApiButLeavesGhostsAndLivePassports() {
        VectorErasureResult result = erasure.erase(priya, CHUNKS, Mode.SOFT_DELETE);

        assertThat(result.pointsTargeted()).isEqualTo(2);
        assertThat(result.pointsStillVisibleInApi()).isZero();      // the API says she is gone...
        assertThat(vectors.ghosts(COLLECTION)).hasSize(2);          // ...the disk disagrees
        assertThat(lineage.liveCopies(priya, CHUNKS)).hasSize(2);   // so ForgetOps keeps the passports LIVE
        assertThat(result.warning()).contains("ghost");
        assertThat(vectors.listSnapshots(COLLECTION)).containsExactly(firstSnapshot);
    }

    @Test
    void purgeRemovesGhostsSnapshotsAndMarksPassportsErased() {
        VectorErasureResult result = erasure.erase(priya, CHUNKS, Mode.PURGE);

        assertThat(result.pointsStillVisibleInApi()).isZero();
        assertThat(vectors.ghosts(COLLECTION)).isEmpty();
        assertThat(lineage.liveCopies(priya, CHUNKS)).isEmpty();
        assertThat(result.purge().snapshotsDeleted()).containsExactly(firstSnapshot);
        assertThat(lineage.liveCopies(priya, "backups.qdrant")).isEmpty();
        // 2 chunk passports + her passport on the deleted snapshot (Rahul's snapshot passport is erased too)
        assertThat(result.passportsErased()).isEqualTo(4);
    }

    @Test
    void theGhostVectorChaosPurgeFoolsEveryTextCheckAndTheNextPurgeIsReal() {
        VectorErasureService careless = new VectorErasureService(vectors, lineage, new FakeEmbeddingModel(), true);
        List<UUID> hers = lineage.liveCopies(priya, CHUNKS).stream().map(p -> UUID.fromString(p.locator().substring(6))).toList();

        careless.erase(priya, CHUNKS, Mode.PURGE);

        assertThat(lineage.liveCopies(priya, CHUNKS)).isEmpty();                    // the passports say ERASED
        assertThat(vectors.retrieve(COLLECTION, hers)).hasSize(2)
                .allSatisfy(h -> assertThat(h.payload()).isEmpty());                // no text left to find...
        assertThat(vectors.vectorOf(COLLECTION, hers.getFirst()))                   // ...but the vector is still hers
                .isEqualTo(new FakeEmbeddingModel().embed("Hi, I am Priya. Call me on +91 98765 43210. I live at 12 MG Road, Indore."));

        hers.forEach(id -> lineage.adopt(priya, CHUNKS, "point:" + id, "support"));             // as the repair does
        careless.erase(priya, CHUNKS, Mode.PURGE);
        assertThat(vectors.retrieve(COLLECTION, hers)).isEmpty();
    }

    @Test
    void theReplacementBackupHoldsEveryoneExceptPriya() {
        VectorErasureResult result = erasure.erase(priya, CHUNKS, Mode.PURGE);

        String replacement = result.purge().replacementSnapshot();
        assertThat(replacement).isNotNull().isNotEqualTo(firstSnapshot);
        assertThat(lineage.occupants("backups.qdrant", "snapshot:" + replacement).subjects())
                .extracting(Occupant::externalRef).containsExactly("cust-rahul");
    }

    @Test
    void rahulIsStillSearchableAfterPriyaIsPurged() {
        erasure.erase(priya, CHUNKS, Mode.PURGE);

        assertThat(vectors.count(COLLECTION)).isEqualTo(1);
        assertThat(vectors.findByPayload(COLLECTION, "customer_ref", "cust-rahul", 10)).hasSize(1);
        UUID rahul = subjects.findByExternalRef("cust-rahul").orElseThrow().id();
        assertThat(lineage.liveCopies(rahul, CHUNKS)).hasSize(1);
    }

    @Test
    void purgingTwiceIsHarmless() {
        erasure.erase(priya, CHUNKS, Mode.PURGE);

        VectorErasureResult again = erasure.erase(priya, CHUNKS, Mode.PURGE);

        assertThat(again.pointsTargeted()).isZero();
        assertThat(again.purge()).isNull();                       // no pointless rebuild
        assertThat(lineage.lineage(priya).copiesByStore().get(CHUNKS))
                .extracting(Passport::status).containsOnly(PassportStatus.ERASED);
    }

    // ---------------------------------------------------------------- Day 9: surgical repair

    /** Rahul's chunk mentions her. Day 4 would throw his chunk away; Day 9 cuts her out and embeds it again. */
    @Test
    void aChunkSheSharesWithRahulIsRepairedNotRemoved() {
        UUID rahulPoint = rahulPoint();
        lineage.adopt(priya, CHUNKS, "point:" + rahulPoint, "test");          // the Cartographer found her there
        float[] vectorBefore = vectors.vectorOf(COLLECTION, rahulPoint).clone();

        VectorErasureResult result = erasure.erase(priya, CHUNKS, Mode.PURGE, HER_DETAILS);

        assertThat(result.pointsTargeted()).isEqualTo(3);                       // her 2 chunks + Rahul's
        assertThat(result.pointsRepaired()).isEqualTo(1);
        assertThat(result.purge().pointsRepaired()).isEqualTo(1);
        String text = String.valueOf(vectors.retrieve(COLLECTION, List.of(rahulPoint)).getFirst().payload().get("text"));
        assertThat(text).isEqualTo("Hello, this is Rahul from Pune. Where is my refund? My friend [forgotten] ([forgotten]) sent me.");
        assertThat(vectors.vectorOf(COLLECTION, rahulPoint)).isNotEqualTo(vectorBefore);   // embedded again
        assertThat(vectors.ghosts(COLLECTION)).isEmpty();                       // the old version left no ghost
        assertThat(vectors.count(COLLECTION)).isEqualTo(1);
        UUID rahul = subjects.findByExternalRef("cust-rahul").orElseThrow().id();
        assertThat(lineage.liveCopies(rahul, CHUNKS)).hasSize(1);              // still Rahul's chunk
        assertThat(lineage.liveCopies(priya, CHUNKS)).isEmpty();               // no longer hers
    }

    @Test
    void whenNoneOfHerDetailsCanBeFoundInASharedChunkItIsRemovedForEveryone() {
        UUID rahulPoint = rahulPoint();
        lineage.adopt(priya, CHUNKS, "point:" + rahulPoint, "test");

        VectorErasureResult result = erasure.erase(priya, CHUNKS, Mode.PURGE, List.of("Bengaluru"));

        assertThat(result.pointsRepaired()).isZero();
        assertThat(vectors.count(COLLECTION)).isZero();                        // when in doubt, take it out...
        UUID rahul = subjects.findByExternalRef("cust-rahul").orElseThrow().id();
        assertThat(lineage.liveCopies(rahul, CHUNKS)).isEmpty();               // ...and say so: it's gone for Rahul too
    }

    /** The step died after the rebuild but before the passports changed. The retry must not remove Rahul's chunk. */
    @Test
    void aRetryAfterARepairNoticesTheRepairAndDoesNotRebuildAgain() {
        UUID rahulPoint = rahulPoint();
        lineage.adopt(priya, CHUNKS, "point:" + rahulPoint, "test");
        erasure.erase(priya, CHUNKS, Mode.PURGE, HER_DETAILS);
        // Simulate the crash: her passport on Rahul's chunk never became ERASED.
        lineage.lineage(priya).copiesByStore().get(CHUNKS).stream()
                .filter(p -> p.locator().equals("point:" + rahulPoint))
                .forEach(p -> passports.markLive(p.id()));
        List<String> snapshots = vectors.listSnapshots(COLLECTION);

        VectorErasureResult retry = erasure.erase(priya, CHUNKS, Mode.PURGE, HER_DETAILS);

        assertThat(retry.purge()).isNull();                                     // no second rebuild
        assertThat(vectors.count(COLLECTION)).isEqualTo(1);                     // Rahul's chunk is still there
        assertThat(vectors.listSnapshots(COLLECTION)).isEqualTo(snapshots);
        assertThat(lineage.liveCopies(priya, CHUNKS)).isEmpty();
    }

    // ---------------------------------------------------------------- Day 19: many at once

    /** "It's not in the index" is what a soft delete looks like too. Her passport is LIVE, so: rebuild. */
    @Test
    void aMissingPointProvesNothing() {
        erasure.erase(priya, CHUNKS, Mode.SOFT_DELETE);
        assertThat(vectors.ghosts(COLLECTION)).hasSize(2);

        VectorErasureResult result = erasure.erase(priya, CHUNKS, Mode.PURGE);

        assertThat(result.purge()).isNotNull();
        assertThat(vectors.ghosts(COLLECTION)).isEmpty();
        assertThat(lineage.liveCopies(priya, CHUNKS)).isEmpty();
    }

    /** Priya and Rahul leave together. His chunk holds both; neither may stay in it. */
    @Test
    void twoPeopleInOneChunkLeaveInTheSameRebuild() throws Exception {
        UUID rahul = subjects.findByExternalRef("cust-rahul").orElseThrow().id();
        lineage.adopt(priya, CHUNKS, "point:" + rahulPoint(), "test");
        UUID anil = UUID.randomUUID();
        subjects.insertSubject(anil, "cust-anil", "key-anil");
        lineage.adopt(anil, CHUNKS, "point:" + rahulPoint(), "test");
        CountDownLatch anilIsFirst = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        AtomicInteger rebuilds = new AtomicInteger();
        ClusterLock lock = new ClusterLock() {
            @Override
            public <T> T alone(String name, Supplier<T> work) {
                if (rebuilds.incrementAndGet() == 1) {
                    anilIsFirst.countDown();
                    try {
                        goOn.await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
                return work.get();
            }
        };
        VectorErasureService together = new VectorErasureService(vectors, lineage, new FakeEmbeddingModel(), lock, false);
        try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
            people.submit(() -> together.erase(anil, CHUNKS, Mode.PURGE, List.of("refund")));
            anilIsFirst.await();                                               // his rebuild is running...
            Future<VectorErasureResult> hers = people.submit(() -> together.erase(priya, CHUNKS, Mode.PURGE, HER_DETAILS));
            Future<VectorErasureResult> his = people.submit(() -> together.erase(rahul, CHUNKS, Mode.PURGE, List.of("Rahul", "Pune")));
            Thread.sleep(300);                                                 // ...so these two wait for the next one
            goOn.countDown();
            assertThat(hers.get().pointsStillVisibleInApi()).isZero();
            assertThat(his.get().pointsStillVisibleInApi()).isZero();
        }

        assertThat(rebuilds.get()).isEqualTo(2);
        assertThat(lineage.liveCopies(priya, CHUNKS)).isEmpty();
        assertThat(lineage.liveCopies(rahul, CHUNKS)).isEmpty();
        assertThat(vectors.scroll(COLLECTION, 10)).allSatisfy(h -> assertThat(String.valueOf(h.payload().get("text")))
                .doesNotContain("Priya", "98765", "Rahul", "Pune"));
    }

    /** Rahul's chunk was repaired for Priya. Later Anil turns out to be in it, and nobody can say where. */
    @Test
    void aChunkRepairedForPriyaIsNotTakenForRepairedForAnil() {
        lineage.adopt(priya, CHUNKS, "point:" + rahulPoint(), "test");
        erasure.erase(priya, CHUNKS, Mode.PURGE, HER_DETAILS);
        UUID anil = UUID.randomUUID();
        subjects.insertSubject(anil, "cust-anil", "key-anil");
        lineage.adopt(anil, CHUNKS, "point:" + rahulPoint(), "test");

        erasure.erase(anil, CHUNKS, Mode.PURGE, List.of("Bengaluru"));

        assertThat(vectors.count(COLLECTION)).isZero();                        // when in doubt, take it out
        assertThat(lineage.liveCopies(anil, CHUNKS)).isEmpty();
    }

    private UUID rahulPoint() {
        return vectors.findByPayload(COLLECTION, "customer_ref", "cust-rahul", 1).getFirst().id();
    }

    @Test
    void onlyKnownVectorStoresCanBeErased() {
        assertThatThrownBy(() -> erasure.erase(priya, "agent.memory", Mode.PURGE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void locatorsMustBePointIds() {
        assertThat(VectorErasureService.pointId("point:11111111-1111-1111-1111-111111111111"))
                .isEqualTo(UUID.fromString("11111111-1111-1111-1111-111111111111"));
        assertThatThrownBy(() -> VectorErasureService.pointId("fact:123")).isInstanceOf(IllegalStateException.class);
    }
}
