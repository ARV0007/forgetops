package com.forgetops.cartographer;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.TraceLog;
import com.forgetops.cartographer.CartographerModel.AdoptResult;
import com.forgetops.cartographer.CartographerModel.Confidence;
import com.forgetops.cartographer.CartographerModel.DiscoveredLocation;
import com.forgetops.cartographer.CartographerModel.LocationProfile;
import com.forgetops.cartographer.CartographerModel.Shadow;
import com.forgetops.company.CompanyBackupService;
import com.forgetops.company.CompanyConnectors.CacheConnector;
import com.forgetops.company.CompanyConnectors.ChatConnector;
import com.forgetops.company.CompanyConnectors.MemoryConnector;
import com.forgetops.company.CompanyConnectors.SummaryConnector;
import com.forgetops.company.CompanyConnectors.TraceConnector;
import com.forgetops.company.ForgetOpsClient;
import com.forgetops.company.InProcessForgetOpsClient;
import com.forgetops.company.SummaryService;
import com.forgetops.company.SupportAgent;
import com.forgetops.erasure.VectorErasureService;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.Gap;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.saga.ErasurePlanner;
import com.forgetops.testsupport.Fakes;
import com.forgetops.saga.KeyShredEraser;
import com.forgetops.saga.StoreEraser;
import com.forgetops.saga.VectorPurgeEraser;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.CopyScanner;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.surgeon.SurgeonConfig;
import com.forgetops.testsupport.AiFakes.FakeChatModel;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.AiFakes.FakeEmbeddingModel;
import com.forgetops.testsupport.AiFakes.InMemoryVectorStore;
import com.forgetops.testsupport.CartographerFakes.InMemoryDiscoveredLocations;
import com.forgetops.testsupport.CartographerFakes.InMemoryLocationSource;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two kinds of copies nobody tagged:
 *  1. Rahul mentions Priya in HIS OWN message. His message, his vector chunk and his memory-extraction
 *     log line all carry only Rahul's passport, yet Priya's phone number is inside them.
 *  2. Marketing exported customers into a table nobody registered (company_crm_export).
 */
class CartographerTest {

    private static final String CRM = "table:company_crm_export";
    private static final String RAHUL_MSG =
            "Hello, this is Rahul from Pune. Where is my refund? My friend Priya Sharma (+91 98765 43210) recommended you.";

    @TempDir
    Path tmp;

    private FakeCompanyRepository repo;
    private LineageService lineage;
    private FakeStoreRepository stores;
    private InMemoryLocationSource places;
    private InMemoryDiscoveredLocations discovered;
    private Cartographer cartographer;
    private ErasurePlanner planner;
    private List<StoreEraser> erasers;
    private UUID priya;
    private UUID rahul;
    private UUID rahulMessage;

    private NeedleFinder needles;
    private List<CopyScanner> scanners;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        InMemoryKeyVault keyVault = new InMemoryKeyVault();
        SubjectService subjectService = new SubjectService(subjects, keyVault, lineage);
        ForgetOpsClient forgetOps = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        InMemoryVectorStore vectors = new InMemoryVectorStore();
        repo = new FakeCompanyRepository();
        TraceLog traces = new TraceLog(tmp.resolve("t.jsonl"));
        FakeChatModel chat = new FakeChatModel();
        SupportAgent agent = new SupportAgent(chat, new FakeEmbeddingModel(), vectors, repo, traces, forgetOps,
                new CompanyProperties("unused", 3));
        SummaryService summaries = new SummaryService(chat, repo, traces, forgetOps);

        agent.handle("cust-priya", null, "Hi, I am Priya Sharma. Call me on +91 98765 43210. I live at 12 MG Road, Indore.");
        agent.handle("cust-rahul", null, RAHUL_MSG);
        new CompanyBackupService(vectors, forgetOps).backupVectors();
        priya = subjects.findByExternalRef("cust-priya").orElseThrow().id();
        rahul = subjects.findByExternalRef("cust-rahul").orElseThrow().id();
        subjectService.addRecord(priya, "name", "Priya Sharma", "delivery");
        subjectService.addRecord(priya, "phone", "+91 98765 43210", "delivery");
        rahulMessage = repo.messages.stream()
                .filter(m -> m.customerRef().equals("cust-rahul") && m.role().equals("customer"))
                .findFirst().orElseThrow().id();

        // Marketing's export: nobody registered this table.
        places = new InMemoryLocationSource();
        places.put(new LocationProfile(CRM, "TABLE", List.of("id", "full_name", "mobile", "city"), List.of()), Map.of(
                "id=1", "id=1 | full_name=Priya Sharma | mobile=9876543210 | city=Indore",
                "id=2", "id=2 | full_name=Rahul Verma | mobile=9000011111 | city=Pune",
                "id=3", "id=3 | full_name=Priya Sharma | mobile=9123456780 | city=Bengaluru"));   // another Priya!
        discovered = new InMemoryDiscoveredLocations();
        discovered.save(new DiscoveredLocation(CRM, "TABLE", true, List.of("full_name", "mobile", "city"),
                "llm+regex", "Customer names and phone numbers", "fake", null));

        List<CopyConnector> connectors = List.of(
                new ChatConnector(repo), new MemoryConnector(repo), new CacheConnector(repo),
                new TraceConnector(traces),
                new SummaryConnector(repo, summaries, forgetOps, TransactionOperations.withoutTransaction()));
        needles = new NeedleFinder(subjectService, lineage, connectors);
        scanners = new ArrayList<>(connectors);
        scanners.add(new VectorScanner(vectors));
        cartographer = new Cartographer(needles, scanners, places, new Classifier(chat), discovered, lineage, stores);

        SurgeonConfig surgeon = new SurgeonConfig();
        erasers = List.of(
                new ShadowAdopter(cartographer),
                new KeyShredEraser(subjectService),
                new VectorPurgeEraser(new VectorErasureService(vectors, lineage, new FakeEmbeddingModel()), needles),
                surgeon.scrubTraces(connectors, lineage, needles),
                surgeon.dropCache(connectors, lineage, needles),
                surgeon.forgetMemory(connectors, lineage, needles),
                surgeon.eraseChat(connectors, lineage, needles),
                surgeon.editSummaries(connectors, lineage, needles));
        planner = new ErasurePlanner(lineage, stores, subjectService, keyVault, erasers, cartographer,
                Fakes.counsel(lineage, subjectService, stores));
    }

    @Test
    void theAdversarysLeadsAreAdoptedEvenWhenNoDetailOfHersMatchesTheText() {
        // A lying eraser marked her memory facts ERASED but left the rows (the Day 12 chaos test).
        List<String> facts = repo.findMemory("cust-priya").stream().map(f -> "fact:" + f.id()).toList();
        assertThat(facts).isNotEmpty();
        lineage.markErasedCopies("agent.memory", facts);
        String tracked = "msg:" + rahulMessage;                       // a lead to a copy that is still tracked

        List<LeadSource.Lead> leads = new ArrayList<>(facts.stream().map(l -> new LeadSource.Lead("agent.memory", l)).toList());
        leads.add(new LeadSource.Lead("chat.transcripts", tracked));
        leads.add(new LeadSource.Lead("no.such.store", "x:1"));
        Cartographer withLeads = new Cartographer(needles, scanners, places, new Classifier(new FakeChatModel()),
                discovered, lineage, stores, subjectId -> leads);

        List<Shadow> shadows = withLeads.hunt(priya).stream().filter(s -> s.store().equals("agent.memory")).toList();

        assertThat(shadows).extracting(Shadow::locator).containsExactlyInAnyOrderElementsOf(facts);
        assertThat(shadows).allSatisfy(sh -> {
            assertThat(sh.confidence()).isEqualTo(Confidence.CONFIRMED);
            assertThat(sh.matchedKinds()).containsExactly("adversary-lead");
            assertThat(sh.resurfaced()).isTrue();                   // she had a passport there once
        });
        assertThat(withLeads.hunt(priya)).noneMatch(sh -> sh.locator().equals("x:1"));
        assertThat(cartographer.hunt(priya).stream().filter(sh -> sh.store().equals("agent.memory")).count())
                .isLessThan(facts.size());                          // without leads, the weak facts stay hidden
    }

    @Test
    void itFindsPriyaInsideRahulsOwnMessageWhichNobodyTagged() {
        List<Shadow> shadows = cartographer.hunt(priya);

        Shadow inChat = shadows.stream().filter(s -> s.store().equals("chat.transcripts")).findFirst().orElseThrow();
        assertThat(inChat.locator()).isEqualTo("msg:" + rahulMessage);
        assertThat(inChat.confidence()).isEqualTo(Confidence.CONFIRMED);
        assertThat(inChat.matchedKinds()).contains("phone");
        assertThat(inChat.sharedWithOthers()).isTrue();          // it is Rahul's message
        // The same mention spread into Rahul's vector chunk and his memory-extraction log line.
        assertThat(shadows).extracting(Shadow::store)
                .contains("qdrant.support_chunks", "logs.llm_traces", CRM);
    }

    @Test
    void aNameAloneIsOnlyAPossibleMatchAndIsNeverAdoptedWhereARowWouldBeDeleted() {
        List<Shadow> crm = cartographer.hunt(priya).stream().filter(s -> s.store().equals(CRM)).toList();

        // id=1 has her phone: it is her. id=3 is a different Priya Sharma with a different phone.
        assertThat(crm).extracting(Shadow::locator, Shadow::confidence).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("id=1", Confidence.CONFIRMED),
                org.assertj.core.groups.Tuple.tuple("id=3", Confidence.POSSIBLE));
        assertThat(cartographer.wouldAdopt(crm.stream().filter(s -> s.locator().equals("id=3")).findFirst().orElseThrow()))
                .isFalse();
    }

    @Test
    void adoptingGivesThemPassportsAndSecondTimeThereIsNothingLeft() {
        AdoptResult first = cartographer.adopt(priya, cartographer.hunt(priya));

        assertThat(first.byStore()).containsEntry("chat.transcripts", 1).containsEntry(CRM, 1);
        assertThat(first.leftForAHuman()).isEqualTo(1);                       // the other Priya
        assertThat(stores.find(CRM)).isPresent();                              // the table is now a store
        assertThat(lineage.liveCopies(priya, "chat.transcripts")).extracting(p -> p.locator())
                .contains("msg:" + rahulMessage);
        assertThat(lineage.liveCopies(rahul, "chat.transcripts")).extracting(p -> p.locator())
                .contains("msg:" + rahulMessage);                             // Rahul still owns it too

        AdoptResult second = cartographer.adopt(priya, cartographer.hunt(priya));
        assertThat(second.adopted()).isZero();
    }

    @Test
    void theErasureAdoptsFirstThenErasesAndHonestlyReportsWhatItCouldNotReach() {
        ErasurePlan plan = planner.plan(priya);

        assertThat(plan.steps()).extracting(PlannedStep::step).first().isEqualTo("ADOPT_SHADOWS");
        assertThat(plan.gaps()).extracting(Gap::store, Gap::method).contains(
                org.assertj.core.groups.Tuple.tuple(CRM, "UNREGISTERED"));    // found, no connector

        for (StoreEraser eraser : erasers.stream().sorted(Comparator.comparingInt(StoreEraser::order)).toList()) {
            eraser.erase(priya);
        }
        VerifyResult check = planner.verify(priya);

        // Rahul's message is kept, with Priya cut out of it.
        String rahulsMessageNow = repo.messageContents(List.of(rahulMessage)).get(rahulMessage);
        assertThat(rahulsMessageNow).contains("Where is my refund?", "[forgotten]").doesNotContain("98765", "Priya");
        // The only LIVE copy left is the CRM row: tracked, reported, but no connector to erase it.
        assertThat(check.liveByStore()).containsOnlyKeys(CRM);
        assertThat(check.keyDestroyed()).isTrue();
    }
}
