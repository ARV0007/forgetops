package com.forgetops.surgeon;

import com.forgetops.lineage.LineageService;
import com.forgetops.saga.StoreEraser;
import com.forgetops.surgeon.SurgeonEraser.Surgery;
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
 *  50 ERASE_CHAT            her own messages go here, after everyone else used them as needles
 *  60 EDIT_SUMMARIES        her lines out, her details cut from everyone else's lines (Day 9; before
 *                           that, REGENERATE_SUMMARIES asked the LLM to rewrite the whole report)
 *  1000 SHRED_KEY           (Day 1/5) always last
 */
@Configuration
public class SurgeonConfig {

    public static final String SCRUB_TRACES = "SCRUB_TRACES";
    public static final String DROP_CACHE = "DROP_CACHE";
    public static final String FORGET_MEMORY = "FORGET_MEMORY";
    public static final String ERASE_CHAT = "ERASE_CHAT";
    public static final String EDIT_SUMMARIES = "EDIT_SUMMARIES";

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
                Surgery.DELETE_OR_REDACT, connector(connectors, "logs.llm_traces"), lineage, needles);
    }

    @Bean
    public StoreEraser dropCache(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(DROP_CACHE, 30,
                "Delete every cached answer her data shaped (caches refill on the next question)",
                Surgery.DELETE_ALL, connector(connectors, "cache.answers"), lineage, needles);
    }

    @Bean
    public StoreEraser forgetMemory(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(FORGET_MEMORY, 40,
                "Delete what the support agent remembers about her",
                Surgery.DELETE_OR_REDACT, connector(connectors, "agent.memory"), lineage, needles);
    }

    @Bean
    public StoreEraser eraseChat(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(ERASE_CHAT, 50,
                "Delete her conversations; cut her details out of replies to other customers",
                Surgery.DELETE_OR_REDACT, connector(connectors, "chat.transcripts"), lineage, needles);
    }

    @Bean
    public StoreEraser editSummaries(List<CopyConnector> connectors, LineageService lineage, NeedleFinder needles) {
        return new SurgeonEraser(EDIT_SUMMARIES, 60,
                "Drop her lines from reports and cut her details out of everyone else's lines (which stay byte-for-byte)",
                Surgery.DELETE_OR_REDACT, connector(connectors, "agent.summaries"), lineage, needles);
    }

    static CopyConnector connector(List<CopyConnector> connectors, String store) {
        return connectors.stream()
                .filter(c -> c.store().equals(store))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No CopyConnector registered for store " + store));
    }
}
