package com.forgetops.surgeon;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportKind;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.Subject;
import com.forgetops.subject.SubjectService;
import com.forgetops.subject.SubjectViews.RecordView;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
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
 *
 * Needles are personal data: they stay inside this JVM, are never logged and never returned
 * to the workflow (Temporal would store them in its history).
 * This is exact matching. Paraphrases ("the lady from Indore") are the Tracer agent's job (Day 8).
 */
@Component
public class NeedleFinder {

    static final int MIN_LENGTH = 4;

    private static final Pattern PHONE = Pattern.compile("(?<![\\d+])\\+?\\d[\\d \\-]{8,15}\\d(?!\\d)");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");
    private static final Pattern WORD = Pattern.compile("\\p{L}{" + MIN_LENGTH + ",}");

    private final SubjectService subjects;
    private final LineageService lineage;
    private final Map<String, CopyConnector> connectors;

    public NeedleFinder(SubjectService subjects, LineageService lineage, List<CopyConnector> connectors) {
        this.subjects = subjects;
        this.lineage = lineage;
        this.connectors = connectors.stream().collect(Collectors.toMap(CopyConnector::store, Function.identity()));
    }

    /** Longest first. Never empty: there is always at least her customer id. */
    public List<String> needlesFor(UUID subjectId) {
        Subject subject = subjects.get(subjectId);
        Set<String> texts = new LinkedHashSet<>();
        Set<String> needles = new LinkedHashSet<>();
        needles.add(subject.externalRef());

        for (RecordView record : subjects.readRecords(subjectId)) {
            if (record.readable() && record.value() != null) {
                texts.add(record.value());
                if (record.field().toLowerCase(Locale.ROOT).contains("name")) {
                    needles.addAll(words(record.value()));
                }
            }
        }
        texts.addAll(originalTexts(subjectId));

        for (String text : texts) {
            needles.add(text.trim());
            needles.addAll(phones(text));
            needles.addAll(emails(text));
        }
        return needles.stream()
                .filter(n -> n != null && n.trim().length() >= MIN_LENGTH)
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
    }

    /** Everything she gave us directly that a connector can read back (e.g. her chat messages). */
    private List<String> originalTexts(UUID subjectId) {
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
    static Set<String> phones(String text) {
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

    static Set<String> emails(String text) {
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
