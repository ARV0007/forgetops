package com.forgetops.erasure;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.TraceLog;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Soft delete vs purge, on the same realistic data the support agent produces. */
class VectorErasureServiceTest {

    private static final String CHUNKS = "qdrant.support_chunks";
    private static final String COLLECTION = "support_chunks";

    @TempDir
    Path tmp;

    private FakeSubjectRepository subjects;
    private LineageService lineage;
    private InMemoryVectorStore vectors;
    private VectorErasureService erasure;
    private String firstSnapshot;
    private UUID priya;

    @BeforeEach
    void setUp() {
        subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        SubjectService subjectService = new SubjectService(subjects, new InMemoryKeyVault(), lineage);
        ForgetOpsClient client = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        vectors = new InMemoryVectorStore();
        SupportAgent agent = new SupportAgent(new FakeChatModel(), new FakeEmbeddingModel(), vectors,
                new FakeCompanyRepository(), new TraceLog(tmp.resolve("t.jsonl")), client,
                new CompanyProperties("unused", 3));
        erasure = new VectorErasureService(vectors, lineage);

        agent.handle("cust-priya", null, "Hi, I am Priya. Call me on +91 98765 43210. I live at 12 MG Road, Indore.");
        agent.handle("cust-priya", null, "Also, what is your return policy?");
        agent.handle("cust-rahul", null, "Hello, this is Rahul from Pune. Where is my refund?");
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
