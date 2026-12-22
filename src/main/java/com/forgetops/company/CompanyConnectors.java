package com.forgetops.company;

import com.forgetops.ai.TraceLog;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.Summary;
import com.forgetops.company.SummaryService.Draft;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.Redaction;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.forgetops.company.CompanyModel.STORE_CACHE;
import static com.forgetops.company.CompanyModel.STORE_CHAT;
import static com.forgetops.company.CompanyModel.STORE_MEMORY;
import static com.forgetops.company.CompanyModel.STORE_SUMMARIES;
import static com.forgetops.company.CompanyModel.STORE_TRACES;

/**
 * The demo company's side of erasure: one CopyConnector per store it owns.
 * ForgetOps says WHICH copies and WHAT to cut; only this company code touches its own tables
 * and files. (In a real deployment these would sit behind a small HTTP endpoint.)
 */
@Configuration
public class CompanyConnectors {

    @Bean
    CopyConnector chatConnector(CompanyRepository repo) {
        return new ChatConnector(repo);
    }

    @Bean
    CopyConnector memoryConnector(CompanyRepository repo) {
        return new MemoryConnector(repo);
    }

    @Bean
    CopyConnector cacheConnector(CompanyRepository repo) {
        return new CacheConnector(repo);
    }

    @Bean
    CopyConnector traceConnector(TraceLog traces) {
        return new TraceConnector(traces);
    }

    @Bean
    CopyConnector summaryConnector(CompanyRepository repo, SummaryService summaries, ForgetOpsClient forgetOps,
                                   PlatformTransactionManager transactions) {
        return new SummaryConnector(repo, summaries, forgetOps, new TransactionTemplate(transactions));
    }

    /** "msg:{uuid}" -> the uuid. A malformed locator is a bug, so it is not retried. */
    static UUID id(String locator, String prefix) {
        if (locator == null || !locator.startsWith(prefix)) {
            throw new IllegalArgumentException("Expected a locator starting with '" + prefix + "' but got " + locator);
        }
        return UUID.fromString(locator.substring(prefix.length()));
    }

    static List<UUID> ids(Collection<String> locators, String prefix) {
        return locators.stream().map(l -> id(l, prefix)).toList();
    }

    static <K> Map<String, String> byLocator(Map<K, String> byKey, String prefix) {
        Map<String, String> out = new LinkedHashMap<>();
        byKey.forEach((k, v) -> out.put(prefix + k, v));
        return out;
    }

    // ------------------------------------------------------------------ chat.transcripts

    public static class ChatConnector implements CopyConnector {
        private static final String PREFIX = "msg:";
        private final CompanyRepository repo;

        public ChatConnector(CompanyRepository repo) {
            this.repo = repo;
        }

        @Override
        public String store() {
            return STORE_CHAT;
        }

        @Override
        public Map<String, String> scanAll() {
            return byLocator(repo.allMessageContents(), PREFIX);
        }

        @Override
        public List<String> locations() {
            return List.of("table:company_chat_message");
        }

        @Override
        public Map<String, String> read(Collection<String> locators) {
            return byLocator(repo.messageContents(ids(locators, PREFIX)), PREFIX);
        }

        @Override
        public int delete(Collection<String> locators) {
            return repo.deleteMessages(ids(locators, PREFIX));
        }

        @Override
        public int redact(Collection<String> locators, Collection<String> needles) {
            int changed = 0;
            for (Map.Entry<UUID, String> row : repo.messageContents(ids(locators, PREFIX)).entrySet()) {
                String cleaned = Redaction.redact(row.getValue(), needles);
                if (!cleaned.equals(row.getValue())) {
                    repo.updateMessageContent(row.getKey(), cleaned);
                    changed++;
                }
            }
            return changed;
        }
    }

    // ------------------------------------------------------------------ agent.memory

    public static class MemoryConnector implements CopyConnector {
        private static final String PREFIX = "fact:";
        private final CompanyRepository repo;

        public MemoryConnector(CompanyRepository repo) {
            this.repo = repo;
        }

        @Override
        public String store() {
            return STORE_MEMORY;
        }

        @Override
        public Map<String, String> scanAll() {
            return byLocator(repo.allFacts(), PREFIX);
        }

        @Override
        public List<String> locations() {
            return List.of("table:company_agent_memory");
        }

        @Override
        public Map<String, String> read(Collection<String> locators) {
            return byLocator(repo.facts(ids(locators, PREFIX)), PREFIX);
        }

        @Override
        public int delete(Collection<String> locators) {
            return repo.deleteFacts(ids(locators, PREFIX));
        }

        @Override
        public int redact(Collection<String> locators, Collection<String> needles) {
            int changed = 0;
            for (Map.Entry<UUID, String> row : repo.facts(ids(locators, PREFIX)).entrySet()) {
                String cleaned = Redaction.redact(row.getValue(), needles);
                if (!cleaned.equals(row.getValue())) {
                    repo.updateFact(row.getKey(), cleaned);
                    changed++;
                }
            }
            return changed;
        }
    }

    // ------------------------------------------------------------------ cache.answers

    public static class CacheConnector implements CopyConnector {
        private static final String PREFIX = "q:";
        private final CompanyRepository repo;

        public CacheConnector(CompanyRepository repo) {
            this.repo = repo;
        }

        @Override
        public String store() {
            return STORE_CACHE;
        }

        @Override
        public Map<String, String> scanAll() {
            return byLocator(repo.allCacheTexts(), PREFIX);
        }

        @Override
        public List<String> locations() {
            return List.of("table:company_answer_cache");
        }

        @Override
        public Map<String, String> read(Collection<String> locators) {
            return byLocator(repo.cacheTexts(keys(locators)), PREFIX);
        }

        @Override
        public int delete(Collection<String> locators) {
            return repo.deleteCache(keys(locators));
        }

        /** A cache never needs surgery: deleting an entry is always safe, it is recomputed on demand. */
        @Override
        public int redact(Collection<String> locators, Collection<String> needles) {
            return delete(locators);
        }

        private static List<String> keys(Collection<String> locators) {
            return locators.stream().map(l -> {
                if (!l.startsWith(PREFIX)) {
                    throw new IllegalArgumentException("Expected a locator starting with 'q:' but got " + l);
                }
                return l.substring(PREFIX.length());
            }).toList();
        }
    }

    // ------------------------------------------------------------------ logs.llm_traces

    public static class TraceConnector implements CopyConnector {
        private static final String PREFIX = "trace:";
        private final TraceLog traces;

        public TraceConnector(TraceLog traces) {
            this.traces = traces;
        }

        @Override
        public String store() {
            return STORE_TRACES;
        }

        @Override
        public Map<String, String> scanAll() {
            return byLocator(traces.allTexts(), PREFIX);
        }

        @Override
        public List<String> locations() {
            return List.of("file:" + traces.file().toAbsolutePath().normalize());
        }

        @Override
        public Map<String, String> read(Collection<String> locators) {
            return byLocator(traces.texts(traceIds(locators)), PREFIX);
        }

        @Override
        public int delete(Collection<String> locators) {
            return traces.delete(traceIds(locators));
        }

        @Override
        public int redact(Collection<String> locators, Collection<String> needles) {
            return traces.redact(traceIds(locators), text -> Redaction.redact(text, needles));
        }

        private static List<String> traceIds(Collection<String> locators) {
            return ids(locators, PREFIX).stream().map(UUID::toString).toList();
        }
    }

    // ------------------------------------------------------------------ agent.summaries

    /**
     * Summaries mix many customers, so they are REBUILT from the messages that are still there.
     * The new summary and the removal of the old one happen in ONE database transaction:
     * a crash leaves either the old summary or the new one, never both and never neither.
     */
    public static class SummaryConnector implements CopyConnector {
        private static final String PREFIX = "summary:";
        private final CompanyRepository repo;
        private final SummaryService summaries;
        private final ForgetOpsClient forgetOps;
        private final TransactionOperations transactions;

        public SummaryConnector(CompanyRepository repo, SummaryService summaries, ForgetOpsClient forgetOps,
                                TransactionOperations transactions) {
            this.repo = repo;
            this.summaries = summaries;
            this.forgetOps = forgetOps;
            this.transactions = transactions;
        }

        @Override
        public String store() {
            return STORE_SUMMARIES;
        }

        @Override
        public Map<String, String> scanAll() {
            return byLocator(repo.allSummaryContents(), PREFIX);
        }

        @Override
        public List<String> locations() {
            return List.of("table:company_summary");
        }

        @Override
        public Map<String, String> read(Collection<String> locators) {
            Map<String, String> out = new LinkedHashMap<>();
            for (UUID id : ids(locators, PREFIX)) {
                repo.findSummary(id).ifPresent(s -> out.put(PREFIX + id, s.content()));
            }
            return out;
        }

        @Override
        public int delete(Collection<String> locators) {
            int deleted = 0;
            for (UUID id : ids(locators, PREFIX)) {
                deleted += repo.deleteSummary(id);
            }
            return deleted;
        }

        @Override
        public int redact(Collection<String> locators, Collection<String> needles) {
            throw new UnsupportedOperationException("Summaries are regenerated, not redacted (surgical edits: Day 9)");
        }

        @Override
        public int regenerate(Collection<String> locators) {
            int rebuilt = 0;
            for (UUID oldId : ids(locators, PREFIX)) {
                Optional<Summary> old = repo.findSummary(oldId);
                if (old.isEmpty()) {
                    continue;   // already rebuilt by an earlier attempt
                }
                List<ChatMessage> messages = repo.findCustomerMessages();
                Draft draft = messages.isEmpty() ? null : summaries.draft(messages);   // LLM call, outside the transaction
                transactions.executeWithoutResult(tx -> {
                    if (draft != null) {
                        UUID newId = UUID.randomUUID();
                        List<UUID> passports = forgetOps.derive(STORE_SUMMARIES, PREFIX + newId, "analytics",
                                draft.sources());
                        repo.insertSummary(new Summary(newId, old.get().period(), draft.content(), passports, null));
                    }
                    repo.deleteSummary(oldId);
                });
                rebuilt++;
            }
            return rebuilt;
        }
    }
}
