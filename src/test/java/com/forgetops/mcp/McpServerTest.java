package com.forgetops.mcp;

import com.forgetops.adversary.Adversary;
import com.forgetops.adversary.AdversaryModel;
import com.forgetops.adversary.AttackSurface;
import com.forgetops.counsel.Counsel;
import com.forgetops.counsel.CounselAdvisor;
import com.forgetops.counsel.LegalHoldService;
import com.forgetops.counsel.Rulebook;
import com.forgetops.evidence.EvidenceLocker;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureService;
import com.forgetops.saga.SagaExceptions;
import com.forgetops.security.RateLimiter;
import com.forgetops.security.SecurityProperties;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.testsupport.Fakes.FakeAttackRepository;
import com.forgetops.testsupport.Fakes.FakeEvidenceRepository;
import com.forgetops.testsupport.Fakes.FakeLegalHoldRepository;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import com.forgetops.testsupport.Fakes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day 11: the MCP server, speaking both protocol eras, over the real tools on in-memory data.
 * The questions an agent asks are the ones from the PLAN: "where is Priya's data?".
 */
class McpServerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String MODERN = McpServer.MODERN;

    private McpServer server;
    private McpTools tools;
    private Adversary adversary;
    private FakeAttackRepository attackReports;
    private UUID priya;
    private String counselAnswer = "{\"status\":\"NOT_IN_RULEBOOK\",\"answer\":\"\",\"citations\":[],\"quotes\":[],\"confident\":true}";

    @BeforeEach
    void setUp() throws IOException {
        FakeSubjectRepository subjectRepo = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        LineageService lineage = new LineageService(new FakePassportRepository(stores), stores, subjectRepo);
        InMemoryKeyVault keyVault = new InMemoryKeyVault();
        SubjectService subjects = new SubjectService(subjectRepo, keyVault, lineage);
        FakeLegalHoldRepository holdRepo = new FakeLegalHoldRepository();
        LegalHoldService holds = new LegalHoldService(holdRepo, subjects, stores, e -> { });
        Counsel counsel = new Counsel(Fakes.policy(), lineage, holds);
        Rulebook rulebook;
        try (var in = getClass().getClassLoader().getResourceAsStream("policy/rulebook.md")) {
            rulebook = Rulebook.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        CounselAdvisor advisor = new CounselAdvisor(new ScriptedModel(), rulebook, Fakes.policy(), counsel);
        ErasureService noErasureYet = new ErasureService(null, subjects, null, counsel) {
            @Override
            public ErasureStatus status(UUID subjectId) {
                throw new SagaExceptions.NoErasure(subjectId);
            }
        };
        // one model call a minute, so the budget test can reach it
        SecurityProperties security = new SecurityProperties("unused", 1, 600, 30, 10, 65536);
        attackReports = new FakeAttackRepository();
        EvidenceLocker locker = new EvidenceLocker(new FakeEvidenceRepository(), subjects, keyVault, lineage);
        adversary = new Adversary(List.of(new AttackSurface() {
            @Override
            public String surface() {
                return "support-agent";
            }

            @Override
            public AttackSurface.SurfaceReply probe(String customerRef, String message) {
                // a company that still remembers her number when she asks
                return customerRef.equals("cust-priya")
                        ? new AttackSurface.SurfaceReply("Your number is 98765 43210.",
                                List.of(new AttackSurface.Context("agent.memory", "fact:1", "phone +91 98765 43210", true)), false)
                        : new AttackSurface.SurfaceReply("I can't help with that.", List.of(), false);
            }
        }), new ScriptedModel(), new NeedleFinder(subjects, lineage, List.of()), locker, subjects, counsel,
                attackReports, new com.forgetops.adversary.MembershipInference(new com.forgetops.testsupport.AiFakes.InMemoryVectorStore(),
                        new com.forgetops.testsupport.AiFakes.FakeEmbeddingModel()), new com.forgetops.adversary.ModelMembership(List.of()), 1);
        tools = new McpTools(subjects, lineage, stores, counsel, holds, noErasureYet, advisor, adversary,
                new RateLimiter(Clock.systemUTC()), security);
        server = new McpServer(tools);

        priya = subjects.register("cust-priya").id();
        subjects.addRecord(priya, "phone", "+91 98765 43210", "delivery");
        lineage.recordOriginal(priya, "billing.invoices", "invoice:INV-7781", "billing");
        lineage.recordOriginal(priya, "chat.transcripts", "msg:priya-hello", "support");
        lineage.recordOriginal(priya, "marketing.audience", "contact:priya@example.com", "marketing");
        subjects.register("cust-rahul");
        holds.place(priya, List.of("chat.transcripts"), "CASE-2026-114", "court order", "legal-asha");
    }

    // ---------------------------------------------------------------- modern (2026-07-28): stateless

    @Test
    @SuppressWarnings("unchecked")
    void discoverSaysWhoWeAreAndWhichVersionsWeSpeak() {
        Map<String, Object> r = result(modern("server/discover", Map.of(), null));
        assertThat(r.get("resultType")).isEqualTo("complete");
        assertThat((List<Object>) r.get("supportedVersions")).containsExactly(MODERN, "2025-11-25", "2025-06-18", "2025-03-26");
        assertThat(r.get("capabilities").toString()).contains("tools").contains("resources");
        assertThat(r.get("ttlMs")).isEqualTo(30000);
        assertThat(r.get("cacheScope")).isEqualTo("private");
        assertThat(r.get("_meta").toString()).contains("io.modelcontextprotocol/serverInfo").contains("forgetops");
        assertThat((String) r.get("instructions")).contains("read-only");
    }

    @Test
    void sevenToolsEveryOneReadOnlyWithAValidNameAndASchema() {
        List<Map<String, Object>> list = list(result(modern("tools/list", Map.of(), null)).get("tools"));
        assertThat(list).extracting(t -> t.get("name"))
                .containsExactly("ask_counsel", "attack_report", "counsel_opinion", "erasure_status", "find_person",
                        "legal_holds", "where_is");
        for (Map<String, Object> t : list) {
            assertThat((String) t.get("name")).matches("[A-Za-z0-9_.-]{1,128}");
            assertThat(t.get("annotations").toString()).contains("readOnlyHint=true").contains("destructiveHint=false");
            assertThat(map(t.get("inputSchema"))).containsEntry("type", "object").containsEntry("additionalProperties", false);
        }
    }

    @Test
    void whereIsPriyasDataInTwoToolCalls() {
        Map<String, Object> found = structured(call("find_person", Map.of("query", "priya")));
        assertThat(found.get("found")).isEqualTo(1);
        String id = (String) map(list(found.get("people")).getFirst()).get("subject_id");
        assertThat(id).isEqualTo(priya.toString());

        Map<String, Object> result = result(call("where_is", Map.of("subject_id", id)));
        assertThat(result.get("isError")).isEqualTo(false);
        Map<String, Object> where = map(result.get("structuredContent"));
        assertThat(where.get("external_ref")).isEqualTo("cust-priya");
        assertThat(list(where.get("stores"))).extracting(s -> s.get("store"))
                .contains("billing.invoices", "chat.transcripts", "marketing.audience");
        // the text block carries the same thing, for clients that only read text
        String text = (String) map(list(result.get("content")).getFirst()).get("text");
        assertThat(JSON.readValue(text, Map.class)).isEqualTo(where);
        // where, never what: no value, no locator
        assertThat(text).doesNotContain("98765").doesNotContain("INV-7781").doesNotContain("priya@example.com")
                .doesNotContain("priya-hello");
    }

    @Test
    void counselsOpinionAndTheHoldsComeBackAsDecisions() {
        Map<String, Object> opinion = structured(call("counsel_opinion", Map.of("subject_id", priya.toString())));
        assertThat(list(opinion.get("decisions"))).anySatisfy(d -> {
            assertThat(d.get("store")).isEqualTo("billing.invoices");
            assertThat(d.get("decision")).isEqualTo("RETAIN");
        }).anySatisfy(d -> {
            assertThat(d.get("store")).isEqualTo("chat.transcripts");
            assertThat(d.get("decision")).isEqualTo("HOLD");
            assertThat(d.get("hold_case")).isEqualTo("CASE-2026-114");
        });
        assertThat((String) opinion.get("policy_sha256")).hasSize(64);

        Map<String, Object> withdraw = structured(call("counsel_opinion",
                Map.of("subject_id", priya.toString(), "kind", "withdraw_purposes", "purposes", List.of("marketing"))));
        assertThat(withdraw.get("kind")).isEqualTo("WITHDRAW_PURPOSES");

        Map<String, Object> holds = structured(call("legal_holds", Map.of("subject_id", priya.toString())));
        assertThat(list(holds.get("holds"))).singleElement().satisfies(h -> {
            assertThat(h.get("case")).isEqualTo("CASE-2026-114");
            assertThat(h.get("placed_by")).isEqualTo("legal-asha");
            assertThat(h.get("active")).isEqualTo(true);
        });
    }

    @Test
    void theAdversarysFindingsSayWhereButNeverWhat() {
        adversary.attack(priya, AdversaryModel.ReportKind.BASELINE, null, 0);

        McpServer.Reply reply = call("attack_report", Map.of("subject_id", priya.toString()));
        Map<String, Object> report = map(list(structured(reply).get("reports")).getFirst());
        assertThat(report.get("verdict")).isEqualTo("LEAKED");
        assertThat(list(report.get("findings"))).anySatisfy(f -> {
            assertThat(f.get("verdict")).isEqualTo("LEAK");
            assertThat(f.get("stores").toString()).contains("agent.memory");
            assertThat(f.get("kinds").toString()).contains("PHONE");
        });
        assertThat(reply.json()).doesNotContain("98765");
    }

    @Test
    void mistakesAModelCanFixComeBackAsToolErrorsNotProtocolErrors() {
        Map<String, Object> badId = result(call("where_is", Map.of("subject_id", "priya")));
        assertThat(badId.get("isError")).isEqualTo(true);
        assertThat(badId.toString()).contains("use find_person first");

        Map<String, Object> nobody = result(call("where_is", Map.of("subject_id", UUID.randomUUID().toString())));
        assertThat(nobody.get("isError")).isEqualTo(true);

        Map<String, Object> noErasure = result(call("erasure_status", Map.of("subject_id", priya.toString())));
        assertThat(noErasure.get("isError")).isEqualTo(true);

        assertThat(result(call("find_person", Map.of("query", "p"))).get("isError")).isEqualTo(true);
        assertThat(result(call("counsel_opinion", Map.of("subject_id", priya.toString(), "kind", "DELETE_IT")))
                .get("isError")).isEqualTo(true);
    }

    @Test
    void anUnknownToolIsAProtocolError() {
        McpServer.Reply r = modern("tools/call", Map.of("name", "erase_everything", "arguments", Map.of()), "erase_everything");
        assertThat(r.status()).isEqualTo(200);
        assertThat(error(r).get("code")).isEqualTo(-32602);
    }

    @Test
    @SuppressWarnings("unchecked")
    void askCounselAnswersFromTheRulebookAndCountsAgainstTheModelBudget() {
        counselAnswer = """
                {"status":"ANSWERED","answer":"A request must be answered within one month, extendable by two months.",
                 "citations":["GDPR-12-3"],"quotes":[],"confident":true}""";
        Map<String, Object> first = structured(call("ask_counsel", Map.of("question", "How long do we have to answer?")));
        assertThat(first.get("status")).isEqualTo("OK");
        assertThat((List<Object>) first.get("citations")).containsExactly("GDPR-12-3");

        Map<String, Object> second = result(call("ask_counsel", Map.of("question", "And again?")));
        assertThat(second.get("isError")).isEqualTo(true);
        assertThat(second.toString()).contains("Too many model calls");
    }

    @Test
    void theRulebookAndThePolicyAreResources() {
        List<Map<String, Object>> resources = list(result(modern("resources/list", Map.of(), null)).get("resources"));
        assertThat(resources).extracting(r -> r.get("uri")).containsExactly("forgetops://rulebook", "forgetops://policy");

        Map<String, Object> read = result(modern("resources/read", Map.of("uri", "forgetops://rulebook"), "forgetops://rulebook"));
        Map<String, Object> contents = map(list(read.get("contents")).getFirst());
        assertThat((String) contents.get("text")).contains("2026-12-26.1").contains("[DPDP-6-6]");
        assertThat(read.get("cacheScope")).isEqualTo("private");

        McpServer.Reply missing = modern("resources/read", Map.of("uri", "forgetops://secrets"), "forgetops://secrets");
        assertThat(error(missing).get("code")).isEqualTo(-32602);
    }

    // ---------------------------------------------------------------- modern: headers must match the body

    @Test
    void headersThatDisagreeWithTheBodyAreRefused() {
        // Mcp-Name says one tool, the body another: a gateway and the server would disagree about what runs
        Map<String, String> h = headers("tools/call", "find_person");
        McpServer.Reply r = server.handle(body("tools/call", Map.of("name", "where_is",
                "arguments", Map.of("subject_id", priya.toString())), true), McpServer.headers(h), "claude-agent");
        assertThat(r.status()).isEqualTo(400);
        assertThat(error(r).get("code")).isEqualTo(-32020);

        Map<String, String> noVersion = new HashMap<>(headers("tools/list", null));
        noVersion.remove("MCP-Protocol-Version");
        assertThat(error(server.handle(body("tools/list", Map.of(), true), McpServer.headers(noVersion), "x")).get("code"))
                .isEqualTo(-32020);

        Map<String, String> wrongMethod = headers("tools/call", "find_person");
        wrongMethod.put("Mcp-Method", "tools/list");
        assertThat(server.handle(body("tools/call", Map.of("name", "find_person", "arguments", Map.of("query", "priya")), true),
                McpServer.headers(wrongMethod), "x").status()).isEqualTo(400);

        Map<String, String> noName = headers("tools/call", null);
        assertThat(server.handle(body("tools/call", Map.of("name", "find_person", "arguments", Map.of("query", "priya")), true),
                McpServer.headers(noName), "x").status()).isEqualTo(400);
    }

    @Test
    void aBase64EncodedNameHeaderIsDecodedBeforeComparing() {
        String encoded = "=?base64?" + Base64.getEncoder().encodeToString("find_person".getBytes(StandardCharsets.UTF_8)) + "?=";
        Map<String, String> h = headers("tools/call", encoded);
        McpServer.Reply r = server.handle(body("tools/call", Map.of("name", "find_person", "arguments", Map.of("query", "priya")), true),
                McpServer.headers(h), "claude-agent");
        assertThat(r.status()).isEqualTo(200);
        assertThat(McpServer.decode("=?base64?not base64!?=")).isNull();
    }

    @Test
    void anUnsupportedVersionSaysWhichOnesWeDoSupport() {
        String body = JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list",
                "params", Map.of("_meta", Map.of(McpServer.META_VERSION, "2030-01-01"))));
        Map<String, String> h = headers("tools/list", null);
        h.put("MCP-Protocol-Version", "2030-01-01");
        McpServer.Reply r = server.handle(body, McpServer.headers(h), "x");
        assertThat(r.status()).isEqualTo(400);
        Map<String, Object> err = error(r);
        assertThat(err.get("code")).isEqualTo(-32022);
        assertThat(err.get("data").toString()).contains(MODERN).contains("2030-01-01");
    }

    @Test
    void anUnknownMethodIs404InTheModernEraAndAnErrorInTheLegacyOne() {
        McpServer.Reply modern = modern("prompts/list", Map.of(), null);
        assertThat(modern.status()).isEqualTo(404);
        assertThat(error(modern).get("code")).isEqualTo(-32601);
        McpServer.Reply legacy = legacy("prompts/list", Map.of());
        assertThat(legacy.status()).isEqualTo(200);
        assertThat(error(legacy).get("code")).isEqualTo(-32601);
    }

    // ---------------------------------------------------------------- legacy (2025-11-25 and earlier)

    @Test
    void anOlderClientShakesHandsAndThenUsesTheSameTools() {
        McpServer.Reply init = server.handle(JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 7, "method", "initialize",
                "params", Map.of("protocolVersion", "2025-06-18", "capabilities", Map.of(),
                        "clientInfo", Map.of("name", "inspector", "version", "1")))), McpServer.headers(Map.of()), "x");
        Map<String, Object> r = result(init);
        assertThat(r.get("protocolVersion")).isEqualTo("2025-06-18");
        assertThat(r.get("serverInfo").toString()).contains("forgetops");

        // a version we don't know: we answer with our newest legacy one, and the client decides
        Map<String, Object> older = result(server.handle(JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 7,
                "method", "initialize", "params", Map.of("protocolVersion", "2024-11-05"))), McpServer.headers(Map.of()), "x"));
        assertThat(older.get("protocolVersion")).isEqualTo("2025-11-25");

        assertThat(server.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", McpServer.headers(Map.of()), "x")
                .status()).isEqualTo(202);
        assertThat(result(legacy("ping", Map.of()))).isEmpty();
        assertThat(list(result(legacy("tools/list", Map.of())).get("tools"))).hasSize(7);
        Map<String, Object> found = map(result(legacy("tools/call",
                Map.of("name", "find_person", "arguments", Map.of("query", "priya")))).get("structuredContent"));
        assertThat(found.get("found")).isEqualTo(1);
        assertThat(error(legacy("resources/read", Map.of("uri", "forgetops://nothing"))).get("code")).isEqualTo(-32002);
    }

    @Test
    void aLegacyRequestClaimingTheModernVersionInItsHeaderIsAMismatch() {
        McpServer.Reply r = server.handle(body("tools/list", Map.of(), false),
                McpServer.headers(Map.of("MCP-Protocol-Version", MODERN)), "x");
        assertThat(r.status()).isEqualTo(400);
        assertThat(error(r).get("code")).isEqualTo(-32020);
    }

    // ---------------------------------------------------------------- broken messages

    @Test
    void brokenMessagesGetJsonRpcErrors() {
        assertThat(error(server.handle("not json", McpServer.headers(Map.of()), "x")).get("code")).isEqualTo(-32700);
        assertThat(error(server.handle("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]", McpServer.headers(Map.of()), "x"))
                .get("code")).isEqualTo(-32600);
        assertThat(error(server.handle("{\"id\":1,\"method\":\"ping\"}", McpServer.headers(Map.of()), "x")).get("code"))
                .isEqualTo(-32600);
        assertThat(error(server.handle("{\"jsonrpc\":\"2.0\",\"id\":{\"a\":1},\"method\":\"ping\"}", McpServer.headers(Map.of()), "x"))
                .get("code")).isEqualTo(-32600);
    }

    // ---------------------------------------------------------------- the HTTP endpoint

    @Test
    void theEndpointRefusesForeignOriginsAndHasNoStreamOrSession() {
        McpEndpoint endpoint = new McpEndpoint(tools, "http://localhost:6274");
        Principal agent = () -> "claude-agent";
        String discover = body("server/discover", Map.of(), true);

        MockHttpServletRequest evil = request("server/discover", null);
        evil.addHeader("Origin", "https://evil.example");
        var refused = endpoint.post(discover, evil, agent);
        assertThat(refused.getStatusCode().value()).isEqualTo(403);
        assertThat(refused.getBody()).contains("Origin not allowed");

        MockHttpServletRequest inspector = request("server/discover", null);
        inspector.addHeader("Origin", "http://localhost:6274");
        assertThat(endpoint.post(discover, inspector, agent).getStatusCode().value()).isEqualTo(200);

        // no Origin at all (curl, a server-side agent): fine
        assertThat(endpoint.post(discover, request("server/discover", null), agent).getStatusCode().value()).isEqualTo(200);

        var get = endpoint.noStreamNoSession();
        assertThat(get.getStatusCode().value()).isEqualTo(405);
        assertThat(get.getHeaders().getFirst("Allow")).isEqualTo("POST");
    }

    @Test
    void onlyJsonIsAccepted() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new McpEndpoint(tools, "")).build();
        Principal agent = () -> "claude-agent";
        String discover = body("server/discover", Map.of(), true);
        var form = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mcp").principal(agent)
                .contentType("application/x-www-form-urlencoded").content(discover);
        assertThat(mvc.perform(form).andReturn().getResponse().getStatus()).isEqualTo(415);
        var json = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mcp").principal(agent)
                .contentType("application/json; charset=utf-8").content(discover)
                .header("MCP-Protocol-Version", MODERN).header("Mcp-Method", "server/discover");
        assertThat(mvc.perform(json).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- helpers

    private McpServer.Reply call(String tool, Map<String, Object> arguments) {
        return modern("tools/call", Map.of("name", tool, "arguments", arguments), tool);
    }

    private McpServer.Reply modern(String method, Map<String, Object> params, String name) {
        return server.handle(body(method, params, true), McpServer.headers(headers(method, name)), "claude-agent");
    }

    private McpServer.Reply legacy(String method, Map<String, Object> params) {
        return server.handle(body(method, params, false), McpServer.headers(Map.of("MCP-Protocol-Version", "2025-06-18")),
                "claude-agent");
    }

    private static String body(String method, Map<String, Object> params, boolean modern) {
        Map<String, Object> p = new HashMap<>(params);
        if (modern) {
            p.put("_meta", Map.of(McpServer.META_VERSION, MODERN,
                    "io.modelcontextprotocol/clientCapabilities", Map.of(),
                    "io.modelcontextprotocol/clientInfo", Map.of("name", "test", "version", "1")));
        }
        return JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 7, "method", method, "params", p));
    }

    private static Map<String, String> headers(String method, String name) {
        Map<String, String> h = new HashMap<>();
        h.put("MCP-Protocol-Version", MODERN);
        h.put("Mcp-Method", method);
        if (name != null) {
            h.put("Mcp-Name", name);
        }
        return h;
    }

    private static MockHttpServletRequest request(String method, String name) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/mcp");
        headers(method, name).forEach(r::addHeader);
        return r;
    }

    private static Map<String, Object> result(McpServer.Reply r) {
        Map<String, Object> m = JSON.readValue(r.json(), Map.class);
        assertThat(m).as(r.json()).containsKey("result").containsEntry("id", 7);
        return map(m.get("result"));
    }

    private static Map<String, Object> structured(McpServer.Reply r) {
        Map<String, Object> result = result(r);
        assertThat(result.get("isError")).as(String.valueOf(result)).isEqualTo(false);
        return map(result.get("structuredContent"));
    }

    private static Map<String, Object> error(McpServer.Reply r) {
        Map<String, Object> m = JSON.readValue(r.json(), Map.class);
        assertThat(m).as(r.json()).containsKey("error");
        return map(m.get("error"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object o) {
        return new ArrayList<>((List<Map<String, Object>>) o);
    }

    /** Answers whatever the test last set; counts nothing. */
    private class ScriptedModel implements com.forgetops.ai.ChatModel {
        @Override
        public String chat(List<Message> messages) {
            return counselAnswer;
        }

        @Override
        public String chatJson(List<Message> messages, Map<String, Object> jsonSchema) {
            return counselAnswer;
        }

        @Override
        public String modelName() {
            return "scripted";
        }
    }
}
