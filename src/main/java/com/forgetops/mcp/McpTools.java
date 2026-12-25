package com.forgetops.mcp;

import com.forgetops.adversary.Adversary;
import com.forgetops.adversary.AdversaryModel.AttackReport;
import com.forgetops.adversary.AdversaryModel.Verdict;
import com.forgetops.counsel.Counsel;
import com.forgetops.counsel.CounselAdvisor;
import com.forgetops.counsel.CounselModel.GroupDecision;
import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.counsel.CounselModel.Opinion;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.counsel.LegalHoldService;
import com.forgetops.lineage.LineageExceptions;
import com.forgetops.lineage.LineageModel.DataStore;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.LineageViews.SubjectLineage;
import com.forgetops.lineage.StoreRepository;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureService;
import com.forgetops.saga.SagaExceptions;
import com.forgetops.security.RateLimiter;
import com.forgetops.security.SecurityProperties;
import com.forgetops.subject.SubjectExceptions;
import com.forgetops.subject.SubjectService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * Day 11: what an AI agent may ask ForgetOps through MCP. Six tools, all READ-ONLY:
 *
 *   find_person      who is this? (by customer reference)
 *   where_is         in which stores do copies of her data live, how many, for which purposes
 *   counsel_opinion  what Counsel would decide for "forget me" or "stop using it for X"
 *   erasure_status   how her erasure is going (steps, holds it waits for, the recount)
 *   legal_holds      holds on her data
 *   ask_counsel      a question answered from the rulebook, with citations (an LLM call, rate-limited)
 *   attack_report    (Day 12) what the Adversary found when it attacked the company's AI for her
 *
 * Data minimisation: results say WHERE her data lives and what was decided, never WHAT it says. No decrypted
 * value, no message text, no locator (a locator is a company-defined string and could itself hold personal data).
 * Starting or approving an erasure is not a tool: that stays with people, through the API, with four eyes.
 */
@Component
public class McpTools {

    private static final Logger log = LoggerFactory.getLogger(McpTools.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String, Object> READ_ONLY = Map.of("readOnlyHint", true, "destructiveHint", false,
            "idempotentHint", true, "openWorldHint", false);
    private static final Map<String, Object> SUBJECT_ID = Map.of("type", "string", "format", "uuid",
            "description", "The person's ForgetOps id (from find_person)");

    private record Tool(String name, String title, String description, Map<String, Object> inputSchema,
                        BiFunction<Map<?, ?>, String, Object> run) {
    }

    private final Map<String, Tool> tools = new TreeMap<>();   // sorted: a deterministic tools/list order
    private final SubjectService subjects;
    private final LineageService lineage;
    private final StoreRepository stores;
    private final Counsel counsel;
    private final LegalHoldService holds;
    private final ErasureService erasures;
    private final CounselAdvisor advisor;
    private final Adversary adversary;
    private final RateLimiter limiter;
    private final int modelCallsPerMinute;

    public McpTools(SubjectService subjects, LineageService lineage, StoreRepository stores, Counsel counsel,
                    LegalHoldService holds, ErasureService erasures, CounselAdvisor advisor, Adversary adversary,
                    RateLimiter limiter, SecurityProperties security) {
        this.subjects = subjects;
        this.lineage = lineage;
        this.stores = stores;
        this.counsel = counsel;
        this.holds = holds;
        this.erasures = erasures;
        this.advisor = advisor;
        this.adversary = adversary;
        this.limiter = limiter;
        this.modelCallsPerMinute = security.expensivePerMinute();

        add("find_person", "Find a person",
                "Find people whose customer reference contains the text (at least 2 characters). Returns up to 10.",
                schema(Map.of("query", Map.of("type", "string", "minLength", 2, "maxLength", 100,
                        "description", "Part of the customer reference, e.g. 'priya'")), List.of("query")),
                (args, caller) -> findPerson(text(args, "query", 2, 100)));
        add("where_is", "Where is her data?",
                "Every store holding copies of this person's data: how many copies are live or erased, and for which "
                        + "purposes. Says where the data is, never what it says.",
                schema(Map.of("subject_id", SUBJECT_ID), List.of("subject_id")),
                (args, caller) -> whereIs(subjectId(args)));
        add("counsel_opinion", "What would Counsel decide?",
                "For each store and purpose: ERASE now, RETAIN until a date (law), KEEP (not part of the request) or "
                        + "HOLD (legal hold), with the rule and its legal basis. A dry run: nothing changes.",
                schema(Map.of("subject_id", SUBJECT_ID,
                        "kind", Map.of("type", "string", "enum", List.of("ERASE_ALL", "WITHDRAW_PURPOSES"),
                                "description", "ERASE_ALL = forget me; WITHDRAW_PURPOSES = stop some uses"),
                        "purposes", Map.of("type", "array", "maxItems", 20, "items", Map.of("type", "string", "maxLength", 40),
                                "description", "For WITHDRAW_PURPOSES, e.g. [\"marketing\"]")), List.of("subject_id")),
                (args, caller) -> opinion(subjectId(args), kind(args), purposes(args)));
        add("erasure_status", "How is her erasure going?",
                "The state of this person's latest erasure: the steps run, what waits for a legal hold, and the final recount.",
                schema(Map.of("subject_id", SUBJECT_ID), List.of("subject_id")),
                (args, caller) -> status(subjectId(args)));
        add("legal_holds", "Legal holds on her data",
                "Active and released legal holds for this person: case, frozen stores, who placed and released them.",
                schema(Map.of("subject_id", SUBJECT_ID), List.of("subject_id")),
                (args, caller) -> holds(subjectId(args)));
        add("attack_report", "What did the Adversary find?",
                "The Adversary's latest attacks on the company's AI for this person (before and during her erasure): "
                        + "the verdict, and per question what it found and in which store. Kinds of detail only "
                        + "(PHONE, NAME...), never the details themselves.",
                schema(Map.of("subject_id", SUBJECT_ID), List.of("subject_id")),
                (args, caller) -> attacks(subjectId(args)));
        add("ask_counsel", "Ask Counsel",
                "A question about the erasure rules, answered only from ForgetOps' rulebook, with citations. With a "
                        + "subject_id, it explains Counsel's decisions for that person. Answers that fail the checks come "
                        + "back as NEEDS_HUMAN.",
                schema(Map.of("question", Map.of("type", "string", "minLength", 3, "maxLength", 1000),
                        "subject_id", SUBJECT_ID), List.of("question")),
                this::ask);
    }

    // ------------------------------------------------------------------ protocol-facing

    public boolean has(String name) {
        return tools.containsKey(name);
    }

    public List<Map<String, Object>> definitions() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Tool t : tools.values()) {
            Map<String, Object> def = new LinkedHashMap<>();
            def.put("name", t.name());
            def.put("title", t.title());
            def.put("description", t.description());
            def.put("inputSchema", t.inputSchema());
            def.put("annotations", READ_ONLY);
            out.add(def);
        }
        return out;
    }

    /**
     * Runs a tool. A problem the caller can fix (a bad id, an unknown person, too many calls) comes back as a
     * tool result with isError=true, so a model can read it and try again; it is not a protocol error.
     */
    public Map<String, Object> call(String name, Map<?, ?> arguments, String caller) {
        Tool tool = tools.get(name);
        try {
            Object structured = JSON.convertValue(tool.run().apply(arguments, caller), Object.class);
            return result(structured, false);
        } catch (IllegalArgumentException | IllegalStateException | SubjectExceptions.NotFound
                 | SagaExceptions.NoErasure | LineageExceptions.UnknownStore e) {
            // our own messages: written for people, safe to show
            return result(Map.of("error", String.valueOf(e.getMessage())), true);
        } catch (org.springframework.web.client.ResourceAccessException e) {
            log.warn("MCP tool {} for {}: a dependency is unreachable: {}", name, caller, e.getMessage());
            return result(Map.of("error", "A service ForgetOps depends on is not reachable right now; try again shortly"), true);
        } catch (RuntimeException e) {
            log.warn("MCP tool {} failed for {}", name, caller, e);
            return result(Map.of("error", "The tool failed; the server log has the details"), true);
        }
    }

    public List<Map<String, Object>> resources() {
        return List.of(
                Map.of("uri", "forgetops://rulebook", "name", "rulebook", "title", "Counsel's rulebook",
                        "description", "The plain-language rules Counsel explains decisions from", "mimeType", "text/plain"),
                Map.of("uri", "forgetops://policy", "name", "policy", "title", "Erasure policy",
                        "description", "The policy as code that decides erase, retain, keep (with its sha256)",
                        "mimeType", "application/json"));
    }

    /** null = no such resource. */
    public Map<String, Object> read(String uri) {
        return switch (uri) {
            case "forgetops://rulebook" -> Map.of("uri", uri, "mimeType", "text/plain",
                    "text", "Rulebook " + advisor.rulebook().version() + " (sha256 " + advisor.rulebook().sha256() + ")\n\n"
                            + advisor.rulebook().asPrompt());
            case "forgetops://policy" -> Map.of("uri", uri, "mimeType", "application/json",
                    "text", JSON.writeValueAsString(counsel.policy()));
            default -> null;
        };
    }

    // ------------------------------------------------------------------ the tools

    private Object findPerson(String query) {
        String q = query.toLowerCase(Locale.ROOT);
        List<Map<String, Object>> people = subjects.list().stream()
                .filter(s -> s.externalRef().toLowerCase(Locale.ROOT).contains(q))
                .limit(10)
                .map(s -> Map.<String, Object>of("subject_id", s.id().toString(), "external_ref", s.externalRef(),
                        "status", s.status().name()))
                .toList();
        return Map.of("query", query, "found", people.size(), "people", people);
    }

    private Object whereIs(UUID subjectId) {
        SubjectLineage l = lineage.lineage(subjectId);
        Map<String, DataStore> registry = new TreeMap<>();
        stores.findAll().forEach(s -> registry.put(s.name(), s));
        List<Map<String, Object>> perStore = new ArrayList<>();
        int live = 0;
        int gone = 0;
        for (Map.Entry<String, List<Passport>> e : new TreeMap<>(l.copiesByStore()).entrySet()) {
            int storeLive = (int) e.getValue().stream().filter(Passport::isLive).count();
            int storeGone = e.getValue().size() - storeLive;
            live += storeLive;
            gone += storeGone;
            DataStore ds = registry.get(e.getKey());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("store", e.getKey());
            row.put("kind", ds == null ? "unregistered" : ds.kind());
            row.put("erasure_method", ds == null ? "UNREGISTERED" : ds.erasureMethod().name());
            row.put("live_copies", storeLive);
            row.put("erased_copies", storeGone);
            row.put("purposes", new TreeSet<>(e.getValue().stream().filter(Passport::isLive).map(Passport::purpose).toList()));
            perStore.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subject_id", subjectId.toString());
        out.put("external_ref", l.externalRef());
        out.put("status", l.subjectStatus());
        out.put("live_copies", live);
        out.put("erased_copies", gone);
        out.put("stores", perStore);
        return out;
    }

    private Object opinion(UUID subjectId, RequestKind kind, List<String> purposes) {
        Opinion o = counsel.opinion(subjectId, kind, purposes);
        List<Map<String, Object>> decisions = new ArrayList<>();
        for (GroupDecision d : o.decisions()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("store", d.store());
            row.put("purpose", d.purpose());
            row.put("copies", d.copies());
            row.put("decision", d.decision().name());
            row.put("rule", d.ruleId());
            row.put("basis", d.basis());
            Optional.ofNullable(d.retainUntil()).ifPresent(v -> row.put("retain_until", v));
            Optional.ofNullable(d.holdCase()).ifPresent(v -> row.put("hold_case", v));
            Optional.ofNullable(d.whenReleased()).ifPresent(v -> row.put("when_released", v.name()));
            decisions.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subject_id", subjectId.toString());
        out.put("kind", o.kind().name());
        out.put("purposes", o.purposes());
        out.put("policy_version", o.policyVersion());
        out.put("policy_sha256", o.policySha256());
        out.put("decisions", decisions);
        return out;
    }

    private Object status(UUID subjectId) {
        ErasureStatus s = erasures.status(subjectId);
        List<Map<String, Object>> steps = new ArrayList<>();
        for (StepResult r : s.steps()) {
            steps.add(Map.of("step", r.step(), "copies_erased", r.copiesErased(), "waiting_for_hold", r.waitingForHold()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subject_id", subjectId.toString());
        out.put("state", s.state().name());
        out.put("requested_by", s.requestedBy());
        out.put("decided_by", s.decidedBy());
        out.put("current_step", s.currentStep());
        out.put("waiting_for_holds", s.waitingFor());
        out.put("steps", steps);
        if (s.verification() != null) {
            out.put("recount", Map.of("copies_that_should_be_gone", s.verification().liveCopies(),
                    "kept_on_purpose", s.verification().keptCopies(), "key_destroyed", s.verification().keyDestroyed()));
        }
        out.put("retention_timers", s.retentionWorkflows());
        out.put("adversary_rounds", s.attacks().stream().map(a -> Map.of("round", a.round(), "verdict", a.verdict(),
                "probes", a.probes(), "leaked", a.leaks(), "exposed", a.exposures(), "expected", a.expected())).toList());
        out.put("repair_needed", s.repairNeeded());
        if (s.forgetScore() != null) {
            out.put("forget_score", Map.of("score", s.forgetScore().score(), "grade", s.forgetScore().grade(),
                    "certificate_id", s.forgetScore().certificateId().toString(), "signed", s.notarized() != null));
        }
        return out;
    }

    private Object attacks(UUID subjectId) {
        List<Map<String, Object>> rounds = new ArrayList<>();
        for (AttackReport r : adversary.reports(subjectId).stream().limit(3).toList()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("kind", r.kind().name());
            row.put("round", r.round());
            row.put("verdict", r.verdict());
            row.put("probes", r.probes());
            row.put("leaked", r.leaks());
            row.put("exposed", r.exposures());
            row.put("untraced", r.untraced());
            row.put("expected", r.expected());
            row.put("finished_at", r.finishedAt());
            row.put("findings", r.findings().stream()
                    .filter(f -> f.verdict() != Verdict.CLEAN)
                    .map(f -> Map.of("question", f.probeNo(), "strategy", f.strategy(), "surface", f.surface(),
                            "verdict", f.verdict().name(), "stores", f.stores(), "kinds", f.needleKinds()))
                    .toList());
            rounds.add(row);
        }
        return Map.of("subject_id", subjectId.toString(), "reports", rounds);
    }

    private Object holds(UUID subjectId) {
        subjects.get(subjectId);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (LegalHold h : holds.all(subjectId)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("case", h.caseRef());
            row.put("stores", h.stores().isEmpty() ? List.of("(every store)") : h.stores());
            row.put("active", h.active());
            row.put("placed_by", h.placedBy());
            row.put("placed_at", h.placedAt().toString());
            if (!h.active()) {
                row.put("released_by", h.releasedBy());
                row.put("released_at", h.releasedAt().toString());
            }
            rows.add(row);
        }
        return Map.of("subject_id", subjectId.toString(), "holds", rows);
    }

    private Object ask(Map<?, ?> args, String caller) {
        String question = text(args, "question", 3, 1000);
        UUID subjectId = args.get("subject_id") == null ? null : subjectId(args);
        RateLimiter.Decision budget = limiter.acquire("caller:" + caller + ":llm", modelCallsPerMinute);
        if (!budget.allowed()) {
            throw new IllegalStateException("Too many model calls this minute; try again in " + budget.retryAfterSeconds() + " s");
        }
        CounselAdvisor.Advice a = advisor.ask(question, subjectId, RequestKind.ERASE_ALL, List.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", a.status());
        out.put("answer", a.answer());
        out.put("citations", a.citations());
        out.put("quotes", a.quotes());
        out.put("problems", a.problems());
        out.put("rulebook_version", a.rulebookVersion());
        return out;
    }

    // ------------------------------------------------------------------ argument checking

    private void add(String name, String title, String description, Map<String, Object> schema,
                     BiFunction<Map<?, ?>, String, Object> run) {
        tools.put(name, new Tool(name, title, description, schema, run));
    }

    private static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", new TreeMap<>(properties));
        s.put("required", required);
        s.put("additionalProperties", false);
        return s;
    }

    private static String text(Map<?, ?> args, String key, int min, int max) {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("'" + key + "' is required");
        }
        String t = s.trim();
        if (t.length() < min || t.length() > max) {
            throw new IllegalArgumentException("'" + key + "' must be " + min + " to " + max + " characters");
        }
        return t;
    }

    private static UUID subjectId(Map<?, ?> args) {
        Object v = args.get("subject_id");
        try {
            return UUID.fromString(String.valueOf(v).trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("'subject_id' must be a ForgetOps id (a UUID); use find_person first");
        }
    }

    private static RequestKind kind(Map<?, ?> args) {
        Object v = args.get("kind");
        if (v == null) {
            return RequestKind.ERASE_ALL;
        }
        try {
            return RequestKind.valueOf(String.valueOf(v).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("'kind' must be ERASE_ALL or WITHDRAW_PURPOSES");
        }
    }

    private static List<String> purposes(Map<?, ?> args) {
        if (!(args.get("purposes") instanceof List<?> list)) {
            return List.of();
        }
        if (list.size() > 20) {
            throw new IllegalArgumentException("At most 20 purposes");
        }
        return list.stream().map(String::valueOf).toList();
    }

    private static Map<String, Object> result(Object structured, boolean isError) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("content", List.of(Map.of("type", "text", "text", JSON.writeValueAsString(structured))));
        out.put("structuredContent", structured);
        out.put("isError", isError);
        return out;
    }
}
