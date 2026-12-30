package com.forgetops.surgeon;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportKind;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.Subject;
import com.forgetops.subject.SubjectService;
import com.forgetops.subject.SubjectViews.RecordView;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Works out what this person's data LOOKS like, so it can be cut out of copies shared with
 * other people. The "needles" are:
 *   - her stored details, decrypted (name, phone, address...). This is why SHRED_KEY runs last.
 *   - her customer id (externalRef)
 *   - the full text of everything she gave us directly (her ORIGINAL copies, e.g. her messages)
 *   - phone numbers and e-mail addresses found in all of the above, in a few common spellings
 *   - the words of her name, so "Priya" alone is caught too
 *   - (Day 9) phrases the Tracer's judge confirmed as hers, from the encrypted evidence locker
 *
 * Needles are personal data: they stay inside this JVM, are never logged and never returned
 * to the workflow (Temporal would store them in its history).
 * This is exact matching. FINDING paraphrases ("the lady from Indore") is the Tracer agent's job (Day 8);
 * once its judge confirms one, it becomes a needle like any other.
 */
@Component
public class NeedleFinder {

    static final int MIN_LENGTH = 4;

    private static final Pattern PHONE = Pattern.compile("(?<![\\d+])\\+?\\d[\\d \\-]{8,15}\\d(?!\\d)");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");
    private static final Pattern MANY_DIGITS = Pattern.compile("\\d{4,}");
    private static final Pattern WORD = Pattern.compile("\\p{L}{" + MIN_LENGTH + ",}");

    private final SubjectService subjects;
    private final LineageService lineage;
    private final Map<String, CopyConnector> connectors;
    private final EvidenceStore evidence;

    @Autowired
    public NeedleFinder(SubjectService subjects, LineageService lineage, List<CopyConnector> connectors,
                        EvidenceStore evidence) {
        this.subjects = subjects;
        this.lineage = lineage;
        this.connectors = connectors.stream().collect(Collectors.toMap(CopyConnector::store, Function.identity()));
        this.evidence = evidence;
    }

    /** Without an evidence locker (tests that don't involve the Tracer). */
    public NeedleFinder(SubjectService subjects, LineageService lineage, List<CopyConnector> connectors) {
        this(subjects, lineage, connectors, EvidenceStore.NONE);
    }

    /**
     * How much a match proves. Cutting her out of a copy already known to contain her may use
     * every needle; deciding that an untracked copy IS her (the Cartographer) needs stronger proof.
     *   UNIQUE  points at one person on its own: phone, e-mail, customer id, a whole message of hers
     *   QUASI   identifies only together with something else: full name, address
     *   WEAK    a single word of her name, or a phrase the judge confirmed: fine for cutting,
     *           never proof on its own
     */
    public enum Weight { UNIQUE, QUASI, WEAK }

    /** One needle, with what it is (never logged, never sent to Temporal: the value is personal data). */
    public record Needle(String kind, String value, Weight weight) {
    }

    /** Who she is in the company's own systems (her customer id), e.g. to find the summary lines she owns. */
    public String customerRef(UUID subjectId) {
        return subjects.get(subjectId).externalRef();
    }

    /** Sentences of at least 20 characters ("Hi, I am Priya Sharma." yes, "Thanks!" no). */
    public static List<String> sentences(String text) {
        return java.util.Arrays.stream(text.split("(?<=[.!?])\\s+|\\R+"))
                .map(String::trim)
                .filter(s -> s.length() >= 20)
                .toList();
    }

    /** All needle values, longest first. Never empty: there is always at least her customer id. */
    public List<String> needlesFor(UUID subjectId) {
        return find(subjectId).stream().map(Needle::value).toList();
    }

    /** Every needle with its kind and weight, longest first. One entry per distinct value (case ignored). */
    public List<Needle> find(UUID subjectId) {
        Subject subject = subjects.get(subjectId);
        Map<String, Needle> byValue = new LinkedHashMap<>();
        add(byValue, new Needle("customer-id", subject.externalRef(), Weight.UNIQUE));

        List<String> texts = new ArrayList<>();
        Set<String> nameWords = new LinkedHashSet<>();
        for (RecordView record : subjects.readRecords(subjectId)) {
            if (!record.readable() || record.value() == null) {
                continue;
            }
            String field = record.field().toLowerCase(Locale.ROOT);
            boolean unique = field.contains("phone") || field.contains("mobile") || field.contains("email");
            add(byValue, new Needle("record:" + field, record.value().trim(), unique ? Weight.UNIQUE : Weight.QUASI));
            if (field.contains("name")) {
                nameWords.addAll(words(record.value()));
                nameWords.forEach(w -> add(byValue, new Needle("name-word", w, Weight.WEAK)));
            }
            texts.add(record.value());
        }
        for (String message : originalTexts(subjectId)) {
            boolean everybodys = everybodySays(message.trim(), subject.externalRef(), nameWords, true);
            if (!everybodys) {
                add(byValue, new Needle("message", message.trim(), Weight.UNIQUE));
            }
            // Day 9: each sentence too. If an earlier step already cut one sentence out of a copy of her
            // message, the whole message no longer matches, but every remaining sentence still does.
            sentences(message).stream().filter(s -> !(s.equals(message.trim()) ? everybodys
                            : everybodySays(s, subject.externalRef(), nameWords, false)))
                    .forEach(s -> add(byValue, new Needle("sentence", s, Weight.WEAK)));
            texts.add(message);
        }
        for (String text : texts) {
            phones(text).forEach(p -> add(byValue, new Needle("phone", p, Weight.UNIQUE)));
            emails(text).forEach(e -> add(byValue, new Needle("email", e, Weight.UNIQUE)));
        }
        for (String phrase : evidence.phrases(subjectId)) {
            add(byValue, new Needle("paraphrase", phrase.trim(), Weight.WEAK));
        }
        return byValue.values().stream()
                .filter(n -> n.value() != null && n.value().length() >= MIN_LENGTH)
                .sorted(Comparator.comparingInt((Needle n) -> n.value().length()).reversed())
                .toList();
    }

    /**
     * Day 19: "Where is my order?" is not her data, even though she wrote it. With a handful of customers nobody
     * noticed; with a thousand, such a sentence pointed at everyone who ever typed it: their messages were taken
     * for hers, and the Adversary raised a false alarm for everybody.
     * A phrase is nobody's when another customer sent exactly the same message, or two others used it in theirs
     * (one could be quoting her). Never when it holds a phone number, an e-mail address or a word of her name.
     * Day 24: any other long number (an order) keeps a sentence hers, but not a whole message that somebody else
     * sent, too: that one is theirs.
     */
    private boolean everybodySays(String phrase, String customerRef, Set<String> nameWords, boolean wholeMessage) {
        String lower = phrase.toLowerCase(Locale.ROOT);
        if (!phones(phrase).isEmpty() || phrase.contains("@")
                || nameWords.stream().anyMatch(w -> lower.contains(w.toLowerCase(Locale.ROOT)))) {
            return false;
        }
        boolean number = MANY_DIGITS.matcher(phrase).find();
        if (number && !wholeMessage) {
            return false;
        }
        int inside = 0;
        int whole = 0;
        for (CopyConnector connector : connectors.values()) {
            CopyConnector.Echo echo = connector.echo(phrase, customerRef);
            inside = Math.max(inside, echo.inTheirWords());
            whole = Math.max(whole, echo.asWholeMessage());
        }
        return whole >= 1 || (inside >= 2 && !number);
    }

    /** First one wins, except that a stronger weight replaces a weaker one for the same value. */
    private static void add(Map<String, Needle> byValue, Needle needle) {
        if (needle.value() == null) {
            return;
        }
        String key = needle.value().trim().toLowerCase(Locale.ROOT);
        Needle current = byValue.get(key);
        if (current == null || needle.weight().ordinal() < current.weight().ordinal()) {
            byValue.put(key, needle);
        }
    }

    /** Everything she gave us directly that a connector can read back (e.g. her chat messages). */
    public List<String> originalTexts(UUID subjectId) {
        List<String> out = new ArrayList<>();
        Map<String, List<Passport>> byStore = lineage.lineage(subjectId).copiesByStore();
        byStore.forEach((store, passports) -> {
            CopyConnector connector = connectors.get(store);
            if (connector == null) {
                return;
            }
            List<String> locators = passports.stream()
                    .filter(Passport::isLive)
                    .filter(p -> p.kind() == PassportKind.ORIGINAL)
                    .map(Passport::locator)
                    .toList();
            if (!locators.isEmpty()) {
                out.addAll(connector.read(locators).values());
            }
        });
        return out;
    }

    /** "+91 98765 43210" -> itself, "919876543210", "9876543210", "98765 43210", "98765-43210". */
    public static Set<String> phones(String text) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = PHONE.matcher(text);
        while (m.find()) {
            String raw = m.group().trim();
            String digits = raw.replaceAll("\\D", "");
            if (digits.length() < 10) {
                continue;
            }
            String last10 = digits.substring(digits.length() - 10);
            out.add(raw);
            out.add(digits);
            out.add(last10);
            out.add(last10.substring(0, 5) + " " + last10.substring(5));
            out.add(last10.substring(0, 5) + "-" + last10.substring(5));
        }
        return out;
    }

    public static Set<String> emails(String text) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = EMAIL.matcher(text);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    static Set<String> words(String name) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = WORD.matcher(name);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }
}
