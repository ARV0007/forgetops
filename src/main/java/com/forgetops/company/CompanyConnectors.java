package com.forgetops.company;

import com.forgetops.ai.TraceLog;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.MarketingContact;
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
import static com.forgetops.company.CompanyModel.STORE_INVOICES;
import static com.forgetops.company.CompanyModel.STORE_MARKETING;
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

    @Bean
    CopyConnector invoiceConnector(CompanyRepository repo) {
        return new InvoiceConnector(repo);
    }

    @Bean
    CopyConnector marketingConnector(CompanyRepository repo, MarketingService marketing) {
        return new MarketingConnector(repo, marketing);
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
        public Echo echo(String phrase, String subjectRef) {
            return repo.echo(phrase, subjectRef);
        }

        /**
         * Day 9: a message in HER conversation is hers (her words, or a reply written to her), even if other
         * customers' chunks were retrieved into it: it is deleted. Messages in other conversations only
         * lose her details.
         */
        @Override
        public Map<String, String> owners(Collection<String> locators) {
            return byLocator(repo.messageCustomers(ids(locators, PREFIX)), PREFIX);
        }

        @Override
        public int excise(Collection<String> locators, String subjectRef, Collection<String> needles) {
            List<String> hers = new java.util.ArrayList<>();
            List<String> others = new java.util.ArrayList<>();
            repo.messageCustomers(ids(locators, PREFIX)).forEach((id, owner) ->
                    (owner.equals(subjectRef) ? hers : others).add(PREFIX + id));
            return delete(hers) + redact(others, needles);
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

        /** Every fact here was written by the LLM, never typed by a customer. */
        @Override
        public boolean machineWritten() {
            return true;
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

        @Override
        public Map<String, String> owners(Collection<String> locators) {
            return byLocator(traces.customers(traceIds(locators)), PREFIX);
        }

        /** Day 9: a log line from HER conversation is hers and is deleted; other lines only lose her details. */
        @Override
        public int excise(Collection<String> locators, String subjectRef, Collection<String> needles) {
            List<String> ids = traceIds(locators);
            Map<String, String> owners = traces.customers(ids);
            List<String> hers = ids.stream().filter(id -> subjectRef != null && subjectRef.equals(owners.get(id))).toList();
            List<String> others = ids.stream().filter(id -> !hers.contains(id)).toList();
            return traces.delete(hers) + traces.redact(others, text -> Redaction.redact(text, needles));
        }

        private static List<String> traceIds(Collection<String> locators) {
            return ids(locators, PREFIX).stream().map(UUID::toString).toList();
        }
    }

    // ------------------------------------------------------------------ agent.summaries

    /**
     * Summaries mix many customers. Day 9: they are EDITED, not rewritten. Each line has an owner, so
     * erasing Priya drops her lines and cuts her details out of the others; Rahul's and Anjali's lines
     * keep every byte (and the summary keeps its id and its passports for them).
     * An old summary without owners can only be REBUILT from the messages that are still there: the new
     * summary and the removal of the old one happen in ONE database transaction, so a crash leaves
     * either the old summary or the new one, never both and never neither.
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

        /** Every line here was written by the LLM. */
        @Override
        public boolean machineWritten() {
            return true;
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

        /** Cut these strings out of every line; lines without them are not touched. */
        @Override
        public int redact(Collection<String> locators, Collection<String> needles) {
            return excise(locators, null, needles);
        }

        /** Drop the lines she owns, cut her details out of the rest. An unowned summary is rebuilt instead. */
        @Override
        public int excise(Collection<String> locators, String subjectRef, Collection<String> needles) {
            int changed = 0;
            for (UUID id : ids(locators, PREFIX)) {
                Optional<Summary> found = repo.findSummary(id);
                if (found.isEmpty()) {
                    continue;
                }
                Summary summary = found.get();
                if (!summary.editable()) {
                    changed += regenerate(List.of(PREFIX + id));
                    continue;
                }
                Edit edit = edit(summary, subjectRef, needles);
                if (!edit.content().equals(summary.content())) {
                    repo.updateSummary(id, edit.content(), edit.owners());
                    changed++;
                }
            }
            return changed;
        }

        record Edit(String content, List<String> owners) {
        }

        /** Pure function, so it can be tested on its own: which lines stay, and what they say. */
        static Edit edit(Summary summary, String subjectRef, Collection<String> needles) {
            List<String> lines = summary.lines();
            List<String> keptLines = new java.util.ArrayList<>();
            List<String> keptOwners = new java.util.ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                String owner = summary.lineOwners().get(i);
                if (subjectRef != null && subjectRef.equals(owner)) {
                    continue;                                     // her own line: gone
                }
                keptLines.add(Redaction.redact(lines.get(i), needles));   // unchanged unless it mentions her
                keptOwners.add(owner);
            }
            return new Edit(String.join("\n", keptLines), keptOwners);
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
                        repo.insertSummary(new Summary(newId, old.get().period(), draft.content(), draft.lineOwners(),
                                passports, null));
                    }
                    repo.deleteSummary(oldId);
                });
                rebuilt++;
            }
            return rebuilt;
        }
    }

    // ------------------------------------------------------------------ billing.invoices (Day 10)

    /**
     * An invoice belongs wholly to one customer, so there is nothing to cut out of it: it is kept whole
     * (while the law requires it) or deleted whole. Counsel decides which, never this connector.
     */
    public static class InvoiceConnector implements CopyConnector {
        private static final String PREFIX = "invoice:";
        private final CompanyRepository repo;

        public InvoiceConnector(CompanyRepository repo) {
            this.repo = repo;
        }

        @Override
        public String store() {
            return STORE_INVOICES;
        }

        @Override
        public Map<String, String> scanAll() {
            Map<String, String> out = new LinkedHashMap<>();
            repo.allInvoices().forEach(i -> out.put(PREFIX + i.id(), i.text()));
            return out;
        }

        @Override
        public List<String> locations() {
            return List.of("table:company_invoice");
        }

        @Override
        public Map<String, String> read(Collection<String> locators) {
            Map<String, String> out = new LinkedHashMap<>();
            repo.findInvoices(ids(locators, PREFIX)).forEach(i -> out.put(PREFIX + i.id(), i.text()));
            return out;
        }

        @Override
        public Map<String, String> owners(Collection<String> locators) {
            Map<String, String> out = new LinkedHashMap<>();
            repo.findInvoices(ids(locators, PREFIX)).forEach(i -> out.put(PREFIX + i.id(), i.customerRef()));
            return out;
        }

        @Override
        public int delete(Collection<String> locators) {
            return repo.deleteInvoices(ids(locators, PREFIX));
        }

        @Override
        public boolean editable() {
            return false;
        }

        /** A tax record must not be edited: redacting one would falsify it. */
        @Override
        public int redact(Collection<String> locators, Collection<String> needles) {
            throw new UnsupportedOperationException("Invoices are kept whole or deleted whole, never edited");
        }
    }

    // ------------------------------------------------------------------ marketing.audience (Day 10)

    /**
     * Deleting a marketing contact first puts a keyed fingerprint of it on the suppression list,
     * so the next import of an old contact list can't bring her back.
     */
    public static class MarketingConnector implements CopyConnector {
        private static final String PREFIX = "contact:";
        private final CompanyRepository repo;
        private final MarketingService marketing;

        public MarketingConnector(CompanyRepository repo, MarketingService marketing) {
            this.repo = repo;
            this.marketing = marketing;
        }

        @Override
        public String store() {
            return STORE_MARKETING;
        }

        @Override
        public Map<String, String> scanAll() {
            Map<String, String> out = new LinkedHashMap<>();
            repo.allMarketingContacts().forEach(c -> out.put(PREFIX + c.id(), c.text()));
            return out;
        }

        /** The suppression list only holds keyed fingerprints; it is part of this store on purpose. */
        @Override
        public List<String> locations() {
            return List.of("table:company_marketing_contact", "table:company_marketing_suppression");
        }

        @Override
        public Map<String, String> read(Collection<String> locators) {
            Map<String, String> out = new LinkedHashMap<>();
            repo.findMarketingContacts(ids(locators, PREFIX)).forEach(c -> out.put(PREFIX + c.id(), c.text()));
            return out;
        }

        @Override
        public Map<String, String> owners(Collection<String> locators) {
            Map<String, String> out = new LinkedHashMap<>();
            repo.findMarketingContacts(ids(locators, PREFIX)).forEach(c -> out.put(PREFIX + c.id(), c.customerRef()));
            return out;
        }

        /** Suppress first, then delete: if the delete is interrupted, she is at worst suppressed twice. */
        @Override
        public int delete(Collection<String> locators) {
            List<MarketingContact> contacts = repo.findMarketingContacts(ids(locators, PREFIX));
            contacts.forEach(marketing::suppress);
            return repo.deleteMarketingContacts(contacts.stream().map(MarketingContact::id).toList());
        }

        /**
         * Restriction: her contacts go on the suppression list, so no campaign reaches her, while the rows
         * themselves stay exactly as they are (a legal hold may require that).
         */
        @Override
        public int restrict(Collection<String> locators) {
            int added = 0;
            for (MarketingContact c : repo.findMarketingContacts(ids(locators, PREFIX))) {
                if (!marketing.isSuppressed(c)) {
                    marketing.suppress(c);
                    added++;
                }
            }
            return added;
        }

        /** A contact row is all hers: "redacting" it means removing it. */
        @Override
        public int redact(Collection<String> locators, Collection<String> needles) {
            return delete(locators);
        }
    }
}
