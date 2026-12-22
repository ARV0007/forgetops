package com.forgetops.company;

import com.forgetops.ai.ChatModel;
import com.forgetops.ai.ChatModel.Message;
import com.forgetops.ai.TraceLog;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.Summary;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.forgetops.company.CompanyModel.STORE_SUMMARIES;
import static com.forgetops.company.CompanyModel.STORE_TRACES;

/**
 * The daily "what happened in support today" summary for the ops team.
 * One text, many customers inside it, so it gets one passport per customer.
 * Note the purpose changes from "support" to "analytics": the Counsel agent (Day 10)
 * will have opinions about that.
 */
@Service
public class SummaryService {

    private final ChatModel chat;
    private final CompanyRepository repo;
    private final TraceLog traces;
    private final ForgetOpsClient forgetOps;

    public SummaryService(ChatModel chat, CompanyRepository repo, TraceLog traces, ForgetOpsClient forgetOps) {
        this.chat = chat;
        this.repo = repo;
        this.traces = traces;
        this.forgetOps = forgetOps;
    }

    public record SummaryResult(UUID summaryId, String period, String content, int messagesUsed,
                                int customersIncluded) {
    }

    /** The LLM's summary of some messages, plus whose data went into it. Writes no summary row. */
    public record Draft(String content, Set<UUID> sources, int messagesUsed, int customersIncluded) {
    }

    public SummaryResult run(String period) {
        List<ChatMessage> messages = repo.findCustomerMessages();
        if (messages.isEmpty()) {
            throw new IllegalStateException("No customer messages to summarise yet");
        }
        Draft draft = draft(messages);
        UUID summaryId = UUID.randomUUID();
        List<UUID> passports = forgetOps.derive(STORE_SUMMARIES, "summary:" + summaryId, "analytics", draft.sources());
        repo.insertSummary(new Summary(summaryId, period, draft.content(), passports, null));
        return new SummaryResult(summaryId, period, draft.content(), draft.messagesUsed(), draft.customersIncluded());
    }

    /** Asks the LLM to summarise these messages and logs the call (with its passports). */
    public Draft draft(List<ChatMessage> messages) {
        StringBuilder transcript = new StringBuilder();
        Set<UUID> sources = new LinkedHashSet<>();
        Set<String> customers = new LinkedHashSet<>();
        for (ChatMessage m : messages) {
            transcript.append("- [").append(m.customerRef()).append("] ").append(m.content()).append('\n');
            sources.addAll(m.passportIds());
            customers.add(m.customerRef());
        }
        List<Message> prompt = List.of(
                Message.system("""
                        Write a short daily support summary for the Dukaan Express operations team.
                        List each customer by name with their issue and any follow-up needed.
                        At most 8 bullet points."""),
                Message.user(transcript.toString()));
        String content = chat.chat(prompt);
        String traceId = traces.write("daily-summary", chat.modelName(), prompt, content);
        forgetOps.derive(STORE_TRACES, "trace:" + traceId, "analytics", sources);
        return new Draft(content, sources, messages.size(), customers.size());
    }
}
