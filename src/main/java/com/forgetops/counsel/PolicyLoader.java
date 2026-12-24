package com.forgetops.counsel;

import com.forgetops.counsel.CounselModel.Decision;
import com.forgetops.counsel.CounselModel.Policy;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.counsel.CounselModel.RetentionClock;
import com.forgetops.counsel.CounselModel.Rule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads policy/erasure-policy.yml once at startup and REFUSES to start the app if the policy is
 * broken (an unknown decision, a RETAIN without a period, a rule for a purpose nobody declared).
 * A typo in a legal rule should stop the deployment, not quietly erase the wrong thing.
 */
@Configuration
public class PolicyLoader {

    private static final Logger log = LoggerFactory.getLogger(PolicyLoader.class);

    @Bean
    Policy erasurePolicy(@Value("${forgetops.counsel.policy:classpath:policy/erasure-policy.yml}") Resource file)
            throws IOException {
        try (InputStream in = file.getInputStream()) {
            Policy policy = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            log.info("Erasure policy {} loaded ({} rules, sha256 {})", policy.version(), policy.rules().size(),
                    policy.sha256().substring(0, 12));
            return policy;
        }
    }

    /** Day 11: the rulebook Counsel explains from; parsed as strictly as the policy. */
    @Bean
    Rulebook rulebook(@Value("${forgetops.counsel.rulebook:classpath:policy/rulebook.md}") Resource file)
            throws IOException {
        try (InputStream in = file.getInputStream()) {
            Rulebook rulebook = Rulebook.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            log.info("Rulebook {} loaded ({} sections, sha256 {})", rulebook.version(), rulebook.sections().size(),
                    rulebook.sha256().substring(0, 12));
            return rulebook;
        }
    }

    /** Parses and validates; throws IllegalStateException with a clear message on any mistake. */
    public static Policy parse(String yaml) {
        Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
        if (!(root instanceof Map<?, ?> doc)) {
            throw new IllegalStateException("The policy must be a YAML map");
        }
        onlyKnownKeys(doc, TOP_KEYS, "The policy");
        String version = required(doc, "version");
        Map<String, String> purposes = new LinkedHashMap<>();
        if (doc.get("purposes") instanceof Map<?, ?> p) {
            p.forEach((k, v) -> purposes.put(String.valueOf(k), String.valueOf(v)));
        }
        if (purposes.isEmpty()) {
            throw new IllegalStateException("The policy declares no purposes");
        }
        List<Rule> rules = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        if (doc.get("rules") instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> r)) {
                    throw new IllegalStateException("Every rule must be a map");
                }
                Rule rule = rule(r);
                if (!ids.add(rule.id())) {
                    throw new IllegalStateException("Two rules are called " + rule.id());
                }
                if (!rule.purpose().equals("*") && !purposes.containsKey(rule.purpose())) {
                    throw new IllegalStateException("Rule " + rule.id() + " is about purpose '" + rule.purpose()
                            + "', which the policy does not declare");
                }
                rules.add(rule);
            }
        }
        return new Policy(version, sha256(yaml), Map.copyOf(purposes), List.copyOf(rules));
    }

    private static Rule rule(Map<?, ?> r) {
        String id = required(r, "id");
        onlyKnownKeys(r, RULE_KEYS, "Rule " + id);
        Decision decide;
        try {
            decide = Decision.valueOf(required(r, "decide").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Rule " + id + ": unknown decision '" + r.get("decide") + "'");
        }
        if (decide == Decision.HOLD || decide == Decision.KEEP) {
            throw new IllegalStateException("Rule " + id + ": HOLD comes from legal holds and KEEP from the request, not from rules");
        }
        List<RequestKind> on = new ArrayList<>();
        if (r.get("requests") instanceof List<?> kinds) {
            for (Object k : kinds) {
                on.add(parseEnum(RequestKind.class, k, id, "request kind"));
            }
        }
        if (on.isEmpty()) {
            on = List.of(RequestKind.values());
        }
        Integer months = null;
        RetentionClock clock = null;
        if (decide == Decision.RETAIN) {
            if (!(r.get("retain") instanceof Map<?, ?> retain) || !(retain.get("months") instanceof Number m)
                    || m.intValue() <= 0) {
                throw new IllegalStateException("Rule " + id + ": RETAIN needs retain.months (a positive number)");
            }
            months = m.intValue();
            clock = retain.get("clock") == null ? RetentionClock.FROM_COPY
                    : parseEnum(RetentionClock.class, retain.get("clock"), id, "retention clock");
        }
        String basis = required(r, "basis").replaceAll("\\s+", " ").trim();
        return new Rule(id, value(r, "purpose", "*"), value(r, "store", "*"), List.copyOf(on), decide, months, clock, basis);
    }

    static final Set<String> TOP_KEYS = Set.of("version", "purposes", "rules");
    static final Set<String> RULE_KEYS = Set.of("id", "purpose", "store", "requests", "decide", "retain", "basis");

    /**
     * A key the loader doesn't know is an error, not something to skip. YAML 1.1 reads some bare words
     * as booleans (on, off, yes, no): a rule written with "on:" would otherwise be silently ignored.
     */
    private static void onlyKnownKeys(Map<?, ?> map, Set<String> known, String where) {
        for (Object key : map.keySet()) {
            if (!(key instanceof String k) || !known.contains(k)) {
                throw new IllegalStateException(where + ": unknown key '" + key + "' (allowed: " + known.stream().sorted().toList()
                        + "). Note: YAML reads a bare on/off/yes/no as true/false.");
            }
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, Object value, String ruleId, String what) {
        try {
            return Enum.valueOf(type, String.valueOf(value).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Rule " + ruleId + ": unknown " + what + " '" + value + "'");
        }
    }

    private static String required(Map<?, ?> map, String key) {
        Object v = map.get(key);
        if (v == null || String.valueOf(v).isBlank()) {
            throw new IllegalStateException("Policy entry is missing '" + key + "'");
        }
        return String.valueOf(v);
    }

    private static String value(Map<?, ?> map, String key, String fallback) {
        Object v = map.get(key);
        return v == null ? fallback : String.valueOf(v);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
