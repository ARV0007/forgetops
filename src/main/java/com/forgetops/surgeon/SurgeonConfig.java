package com.forgetops.surgeon;

import com.forgetops.lineage.LineageService;
import com.forgetops.saga.StoreEraser;
import com.forgetops.surgeon.SurgeonEraser.Surgery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Set;

/**
 * The surgeon's steps, one per store. Order matters:
 *  10 SCRUB_TRACES          first, while her messages still exist to recognise her by
 *  20 PURGE_VECTORS         (Day 4, defined in the saga package)
 *  30 DROP_CACHE
 *  40 FORGET_MEMORY
 *  44 RESTRICT_MARKETING    Day 10: stop all campaigns to her now, even if a hold freezes the deletion
 *  45 DELETE_MARKETING      Day 10: campaign contacts (suppressed first, so she is never re-added)
 *  50 ERASE_CHAT            her own messages go here, after everyone else used them as needles
 *  52 DELETE_RETURNS       Day 17: return requests with her pick-up address
 *  55 DELETE_INVOICES       Day 10: usually RETAINED by Counsel; runs when the retention timer ends
 *  56 DELETE_TRAINING_ROWS  Day 16: her messages in the training set (and opt her out of later runs)
 *  57 UNLEARN_MODEL        Day 16 (unlearn package): retrain only her shard, without her
 *  60 EDIT_SUMMARIES        her lines out, her details cut from everyone else's lines (Day 9; before
 *                           that, REGENERATE_SUMMARIES asked the LLM to rewrite the whole report)
 *  1000 SHRED_KEY           (Day 1/5) always last
 */
@Configuration
public class SurgeonConfig {

    private static final Logger log = LoggerFactory.getLogger(SurgeonConfig.class);

    /** Day 12 chaos test: the store whose connector pretends to delete (empty = off). Refused in prod. */
    private final String lyingStore;

    /** Tests: no chaos. */
    public SurgeonConfig() {
        this("");
    }

    @Autowired
    public SurgeonConfig(@Value("${forgetops.chaos.lying-eraser:}") String lyingStore) {
        this.lyingStore = lyingStore == null ? "" : lyingStore.trim();
        if (!this.lyingStore.isEmpty()) {
            log.warn("CHAOS TEST ARMED: the eraser for {} will pretend to delete and keep everything", this.lyingStore);
        }
    }

    CopyConnector armed(CopyConnector connector) {
        return connector.store().equals(lyingStore) ? new LyingConnector(connector) : connector;
    }

    public static final String SCRUB_TRACES = "SCRUB_TRACES";
    public static final String DROP_CACHE = "DROP_CACHE";
    public static final String FORGET_MEMORY = "FORGET_MEMORY";
    public static final String ERASE_CHAT = "ERASE_CHAT";
    public static final String EDIT_SUMMARIES = "EDIT_SUMMARIES";
    public static final String RESTRICT_MARKETING = "RESTRICT_MARKETING";
    public static final String DELETE_MARKETING = "DELETE_MARKETING";
    public static final String DELETE_INVOICES = "DELETE_INVOICES";
    public static final String DELETE_TRAINING_ROWS = "DELETE_TRAINING_ROWS";
    public static final String DELETE_RETURNS = "DELETE_RETURNS";

    /**
     * Stores where a copy shared with other people is only REDACTED, never deleted. The Cartographer
     * may adopt an uncertain match only here: the worst outcome is one name cut out of a sentence.
     */
    public static final Set<String> REDACTS_SHARED_COPIES =
            Set.of("logs.llm_traces", "agent.memory", "chat.transcripts", "agent.summaries");

    @Bean
    public StoreEraser scrubTraces(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(SCRUB_TRACES, 10,
                "Delete log lines only she is in; cut her details out of log lines shared with others",
                Surgery.DELETE_OR_REDACT, armed(connector(connectors, "logs.llm_traces")), lineage, needles);
    }

    @Bean
    public StoreEraser dropCache(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(DROP_CACHE, 30,
                "Delete every cached answer her data shaped (caches refill on the next question)",
                Surgery.DELETE_ALL, armed(connector(connectors, "cache.answers")), lineage, needles);
    }

    @Bean
    public StoreEraser forgetMemory(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(FORGET_MEMORY, 40,
                "Delete what the support agent remembers about her",
                Surgery.DELETE_OR_REDACT, armed(connector(connectors, "agent.memory")), lineage, needles);
    }

    @Bean
    public StoreEraser eraseChat(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(ERASE_CHAT, 50,
                "Delete her conversations; cut her details out of replies to other customers",
                Surgery.DELETE_OR_REDACT, armed(connector(connectors, "chat.transcripts")), lineage, needles);
    }

    @Bean
    public StoreEraser editSummaries(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(EDIT_SUMMARIES, 60,
                "Drop her lines from reports and cut her details out of everyone else's lines (which stay byte-for-byte)",
                Surgery.DELETE_OR_REDACT, armed(connector(connectors, "agent.summaries")), lineage, needles);
    }

    @Bean
    public StoreEraser restrictMarketing(List<CopyConnector> connectors, LineageService lineage) {
        return new RestrictEraser(RESTRICT_MARKETING, 44,
                "Stop every campaign to her now (suppression list); allowed even while a hold preserves the contacts",
                armed(connector(connectors, "marketing.audience")), lineage);
    }

    @Bean
    public StoreEraser deleteMarketing(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(DELETE_MARKETING, 45,
                "Put her contacts on the suppression list (a keyed fingerprint), then delete them from every campaign",
                Surgery.DELETE_ALL, armed(connector(connectors, "marketing.audience")), lineage, needles);
    }

    @Bean
    public StoreEraser deleteInvoices(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(DELETE_INVOICES, 55,
                "Delete her invoices (only once no law requires keeping them)",
                Surgery.DELETE_ALL, armed(connector(connectors, "billing.invoices")), lineage, needles);
    }

    @Bean
    public StoreEraser deleteReturns(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(DELETE_RETURNS, 52,
                "Delete her return requests; cut her details out of other customers' requests",
                Surgery.DELETE_OR_REDACT, armed(connector(connectors, "returns.requests")), lineage, needles);
    }

    @Bean
    public StoreEraser deleteTrainingRows(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(DELETE_TRAINING_ROWS, 56,
                "Delete her messages from the training set and never copy them there again; cut her details out of others' rows",
                Surgery.DELETE_OR_REDACT, armed(connector(connectors, "ml.training_set")), lineage, needles);
    }

    static CopyConnector connector(List<CopyConnector> connectors, String store) {
        return connectors.stream()
                .filter(c -> c.store().equals(store))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No CopyConnector registered for store " + store));
    }
}
