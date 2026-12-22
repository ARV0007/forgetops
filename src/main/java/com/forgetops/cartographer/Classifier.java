package com.forgetops.cartographer;

import com.forgetops.ai.ChatModel;
import com.forgetops.ai.ChatModel.Message;
import com.forgetops.cartographer.CartographerModel.LocationProfile;
import com.forgetops.surgeon.NeedleFinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Decides whether a table or file holds personal data. Two judges:
 *
 *  1. The LLM reads the column names and a few sample rows, the way a privacy auditor would.
 *     It understands meaning: "full_name", "city" and a free-text "notes" column are personal,
 *     "sku" and "price_inr" are not. Regex can't see that.
 *  2. A regex looks for phone numbers and e-mail addresses in the samples.
 *
 * Guardrails around the LLM:
 *  - regex can only ADD to the verdict, never remove: a phone number is personal data whatever
 *    the model says (fail towards caution);
 *  - columns the model names must really exist (no hallucinated columns);
 *  - if the model fails or returns junk, the regex verdict stands alone.
 * The model runs locally (Ollama), so the sample rows never leave the machine.
 */
@Component
public class Classifier {

    private static final Logger log = LoggerFactory.getLogger(Classifier.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static final Map<String, Object> SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of(
                    "personal", Map.of("type", "boolean"),
                    "personalColumns", Map.of("type", "array", "items", Map.of("type", "string")),
                    "reason", Map.of("type", "string")),
            "required", List.of("personal", "personalColumns", "reason"));

    static final String SYSTEM = """
            You audit a company's data for privacy. You are shown ONE table or file: its name, its columns
            and a few sample rows. Decide whether it holds personal data about identifiable people: names,
            phone numbers, e-mail addresses, home addresses, ID numbers, or free-text notes about a person.
            Product catalogs, prices, settings and statistics about many people are NOT personal data.
            Answer only with JSON: "personal" (true or false), "personalColumns" (column names exactly as
            shown, empty if none) and "reason" (one short sentence).""";

    public record Classification(boolean personal, List<String> personalColumns, String decidedBy,
                                 String reason, String model) {
    }

    private final ChatModel chat;

    public Classifier(ChatModel chat) {
        this.chat = chat;
    }

    public Classification classify(LocationProfile profile) {
        Set<String> regexColumns = regexColumns(profile);
        Verdict llm = askModel(profile);

        boolean llmSaysPersonal = llm != null && llm.personal();
        boolean regexSaysPersonal = !regexColumns.isEmpty();
        Set<String> columns = new LinkedHashSet<>();
        for (String column : profile.columns()) {       // keep the table's own column order
            boolean byLlm = llm != null && llm.columns().contains(column.toLowerCase(Locale.ROOT));
            if (byLlm || regexColumns.contains(column)) {
                columns.add(column);
            }
        }
        String decidedBy;
        if (llmSaysPersonal && regexSaysPersonal) {
            decidedBy = "llm+regex";
        } else if (llmSaysPersonal) {
            decidedBy = "llm";
        } else if (regexSaysPersonal) {
            decidedBy = llm == null ? "regex (llm unavailable)" : "regex (overruled the llm)";
        } else {
            decidedBy = "none";
        }
        String reason = llm != null && !llm.reason().isBlank()
                ? llm.reason()
                : regexSaysPersonal ? "Phone numbers or e-mail addresses in " + String.join(", ", regexColumns)
                : "No sign of personal data";
        return new Classification(llmSaysPersonal || regexSaysPersonal, List.copyOf(columns), decidedBy,
                truncate(reason, 240), chat.modelName());
    }

    /** Columns whose sample values contain a phone number or an e-mail address. */
    static Set<String> regexColumns(LocationProfile profile) {
        Set<String> out = new LinkedHashSet<>();
        for (Map<String, String> row : profile.samples()) {
            row.forEach((column, value) -> {
                if (value != null && (!NeedleFinder.phones(value).isEmpty() || !NeedleFinder.emails(value).isEmpty())) {
                    out.add(column);
                }
            });
        }
        return out;
    }

    private record Verdict(boolean personal, Set<String> columns, String reason) {
    }

    private Verdict askModel(LocationProfile profile) {
        try {
            String raw = chat.chatJson(List.of(Message.system(SYSTEM), Message.user(render(profile))), SCHEMA);
            Map<?, ?> parsed = JSON.readValue(raw, Map.class);
            boolean personal = Boolean.TRUE.equals(parsed.get("personal"));
            Set<String> real = new LinkedHashSet<>();
            profile.columns().forEach(c -> real.add(c.toLowerCase(Locale.ROOT)));
            Set<String> columns = new LinkedHashSet<>();
            if (parsed.get("personalColumns") instanceof List<?> named) {
                for (Object c : named) {
                    String column = String.valueOf(c).trim().toLowerCase(Locale.ROOT);
                    if (real.contains(column)) {          // drop columns the model made up
                        columns.add(column);
                    }
                }
            }
            String reason = parsed.get("reason") == null ? "" : String.valueOf(parsed.get("reason"));
            return new Verdict(personal, columns, reason);
        } catch (RuntimeException e) {
            log.warn("The model could not classify {}: {}", profile.name(), e.toString());
            return null;
        }
    }

    static String render(LocationProfile profile) {
        List<String> lines = new ArrayList<>();
        lines.add("Location: " + profile.kind().toLowerCase(Locale.ROOT) + " " + profile.name());
        lines.add("Columns: " + String.join(", ", profile.columns()));
        lines.add("Sample rows:");
        int i = 1;
        for (Map<String, String> row : profile.samples()) {
            lines.add(i++ + ". " + CompanyDataSources.render(row));
        }
        return String.join("\n", lines);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
