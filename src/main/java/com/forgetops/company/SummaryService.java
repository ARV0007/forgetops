package com.forgetops.company;

import com.forgetops.ai.ChatModel;
import com.forgetops.ai.ChatModel.Message;
import com.forgetops.ai.TraceLog;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.Summary;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.forgetops.company.CompanyModel.STORE_SUMMARIES;
import static com.forgetops.company.CompanyModel.STORE_TRACES;

/**
 * The daily "what happened in support today" summary for the ops team.
 * One text, many customers inside it, so it gets one passport per customer.
 * Note the purpose changes from "support" to "analytics": the Counsel agent (Day 10)
 * will have opinions about that.
 *
 * Day 9: the summary is written ONE LINE PER CUSTOMER, and the company keeps whose line is whose
 * (line_owners). This costs nothing when writing, and it is the difference between "erasing Priya
 * means asking the LLM to rewrite the whole report" (and Rahul's and Anjali's lines come out
 * worded differently) and "delete her line, leave every other byte alone".
 * Lesson: keep provenance at the same granularity you will one day need to erase at.
 */
@Service
public class SummaryService {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    static final Map<String, Object> LINES_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of("lines", Map.of(
                    "type", "array",
                    "items", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "customer", Map.of("type", "string"),
                                    "text", Map.of("type", "string")),
                            "required", List.of("customer", "text")))),
            "required", List.of("lines"));

    static final String PROMPT = """
            Write a short daily support summary for the Dukaan Express operations team.
            Write exactly ONE line per customer: their name, their issue and any follow-up needed.
            Each message below starts with the customer's id in square brackets.
            Answer only with JSON: {"lines": [{"customer": "<that id, exactly as given>", "text": "<the line>"}]}""";

    private final ChatModel chat;
    private final CompanyRepository repo;
    private final TraceLog traces;
    private final ForgetOpsClient forgetOps;

    public SummaryService(@Qualifier("shopChatModel") ChatModel chat, CompanyRepository repo, TraceLog traces, ForgetOpsClient forgetOps) {
        this.chat = chat;
        this.repo = repo;
        this.traces = traces;
        this.forgetOps = forgetOps;
    }

    public record SummaryResult(UUID summaryId, String period, String content, int messagesUsed,
                                int customersIncluded) {
    }

    /**
     * The LLM's summary of some messages, plus whose data went into it. Writes no summary row.
     * lineOwners.get(i) is the customer line i is about ("" if the model named an id we never gave it).
     */
    public record Draft(String content, List<String> lineOwners, Set<UUID> sources, int messagesUsed,
                        int customersIncluded) {
    }

    public SummaryResult run(String period) {
        List<ChatMessage> messages = repo.findCustomerMessages();
        if (messages.isEmpty()) {
            throw new IllegalStateException("No customer messages to summarise yet");
        }
        Draft draft = draft(messages);
        UUID summaryId = UUID.randomUUID();
        List<UUID> passports = forgetOps.derive(STORE_SUMMARIES, "summary:" + summaryId, "analytics", draft.sources());
        repo.insertSummary(new Summary(summaryId, period, draft.content(), draft.lineOwners(), passports, null));
        return new SummaryResult(summaryId, period, draft.content(), draft.messagesUsed(), draft.customersIncluded());
    }

    /** Asks the LLM to summarise these messages, one line per customer, and logs the call (with its passports). */
    public Draft draft(List<ChatMessage> messages) {
        StringBuilder transcript = new StringBuilder();
        Set<UUID> sources = new LinkedHashSet<>();
        Set<String> customers = new LinkedHashSet<>();
        for (ChatMessage m : messages) {
            transcript.append("- [").append(m.customerRef()).append("] ").append(m.content()).append('\n');
            sources.addAll(m.passportIds());
            customers.add(m.customerRef());
        }
        List<Message> prompt = List.of(Message.system(PROMPT), Message.user(transcript.toString()));
        String raw = chat.chatJson(prompt, LINES_SCHEMA);
        String traceId = traces.write("daily-summary", chat.modelName(), prompt, raw);
        forgetOps.derive(STORE_TRACES, "trace:" + traceId, "analytics", sources);

        List<String> lines = new ArrayList<>();
        List<String> owners = new ArrayList<>();
        parse(raw, customers, lines, owners);
        if (lines.isEmpty()) {
            // Unparseable: keep the text so the ops team still gets a report, but it has no owners
            // (it can only be rebuilt, not edited line by line).
            return new Draft(raw, List.of(), sources, messages.size(), customers.size());
        }
        return new Draft(String.join("\n", lines), owners, sources, messages.size(), customers.size());
    }

    /** One "- text" line per item; a line break inside a text would shift every owner after it, so it is flattened. */
    static void parse(String raw, Set<String> customers, List<String> lines, List<String> owners) {
        try {
            Map<?, ?> parsed = JSON.readValue(raw, Map.class);
            if (!(parsed.get("lines") instanceof List<?> items)) {
                return;
            }
            for (Object item : items) {
                if (item instanceof Map<?, ?> m && m.get("text") != null) {
                    String text = String.valueOf(m.get("text")).replaceAll("\\s*\\R\\s*", " ").trim();
                    if (text.isEmpty()) {
                        continue;
                    }
                    lines.add("- " + text);
                    owners.add(owner(String.valueOf(m.get("customer")), customers));
                }
            }
        } catch (RuntimeException e) {
            lines.clear();
            owners.clear();
        }
    }

    /**
     * The id the model wrote, matched to a real customer id: exactly, or else the ONE customer id it is
     * part of (or that is part of it), e.g. "[cust-priya-17]" or "cust-priya". Anything else: "" (unknown),
     * and that line can only be redacted, never dropped as somebody's own.
     */
    static String owner(String written, Set<String> customers) {
        String w = written.trim().replaceAll("^\\[|\\]$", "");
        if (customers.contains(w)) {
            return w;
        }
        if (w.length() < 4) {
            return "";
        }
        List<String> candidates = customers.stream()
                .filter(c -> c.contains(w) || w.contains(c))
                .toList();
        return candidates.size() == 1 ? candidates.getFirst() : "";
    }
}
