package com.forgetops.lineage;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportKind;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageViews.CopyOccupants;
import com.forgetops.lineage.LineageViews.Descendant;
import com.forgetops.lineage.LineageViews.Occupant;
import com.forgetops.lineage.LineageViews.SubjectLineage;
import com.forgetops.subject.Subject;
import com.forgetops.subject.SubjectExceptions;
import com.forgetops.subject.SubjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Data passports: one tag per copy of a person's data.
 *
 * The key idea is TAINT PROPAGATION. When something new is made from existing copies
 * (a RAG chunk from a chat, a summary from ten chats, a cached answer from a summary),
 * the new thing inherits a passport for EVERY person whose data went into it.
 * So a summary built from Priya's and Rahul's chats gets two passports, and erasing
 * Priya later knows that summary has to be cleaned too.
 */
@Service
public class LineageService {

    private final PassportRepository passports;
    private final StoreRepository stores;
    private final SubjectRepository subjects;

    public LineageService(PassportRepository passports, StoreRepository stores, SubjectRepository subjects) {
        this.passports = passports;
        this.stores = stores;
        this.subjects = subjects;
    }

    /** A copy the person gave us directly (their chat message, a database field...). */
    @Transactional
    public Passport recordOriginal(UUID subjectId, String store, String locator, String purpose) {
        requireSubject(subjectId);
        requireStore(store);
        return insert(subjectId, store, locator, purpose, PassportKind.ORIGINAL, List.of());
    }

    /**
     * A copy nobody registered, found by the Cartographer (Day 7). Gets a DISCOVERED passport.
     * If she already had a passport for this copy that says ERASED/NEUTRALIZED, the copy clearly
     * still exists, so that passport goes back to LIVE. Safe to call twice.
     */
    @Transactional
    public Passport adopt(UUID subjectId, String store, String locator, String purpose) {
        requireSubject(subjectId);
        requireStore(store);
        Optional<Passport> existing = passports.findByCopy(store, locator).stream()
                .filter(p -> p.subjectId().equals(subjectId))
                .reduce((older, newer) -> older.isLive() ? older : newer);      // the living one, else the newest
        if (existing.isPresent()) {
            if (!existing.get().isLive()) {
                passports.markLive(existing.get().id());
            }
            return passports.findById(existing.get().id()).orElseThrow();
        }
        return insert(subjectId, store, locator, purpose, PassportKind.DISCOVERED, List.of());
    }

    /**
     * Something new was made from existing copies. Creates one DERIVED passport per person
     * found in the sources, each pointing back only at that person's own source passports.
     */
    @Transactional
    public List<Passport> derive(String store, String locator, String purpose, List<UUID> sourcePassportIds) {
        requireStore(store);
        Set<UUID> wanted = new HashSet<>(sourcePassportIds);
        List<Passport> sources = passports.findAllById(wanted);
        if (sources.size() != wanted.size()) {
            Set<UUID> found = sources.stream().map(Passport::id).collect(Collectors.toSet());
            wanted.removeAll(found);
            throw new LineageExceptions.PassportNotFound(wanted);
        }
        sources.stream().filter(s -> !s.isLive()).findFirst().ifPresent(s -> {
            throw new LineageExceptions.SourceNotLive(s.id());
        });

        // Group the sources by person, keeping a stable order so results are predictable.
        Map<UUID, List<UUID>> sourcesBySubject = new LinkedHashMap<>();
        for (Passport s : sources) {
            sourcesBySubject.computeIfAbsent(s.subjectId(), k -> new ArrayList<>()).add(s.id());
        }

        List<Passport> created = new ArrayList<>();
        sourcesBySubject.forEach((subjectId, parentIds) ->
                created.add(insert(subjectId, store, locator, purpose, PassportKind.DERIVED, parentIds)));
        return created;
    }

    /** "Where does this person live?" Every copy, grouped by store, plus a Mermaid graph. */
    public SubjectLineage lineage(UUID subjectId) {
        Subject subject = requireSubject(subjectId);
        List<Passport> all = passports.findBySubject(subjectId);

        Map<PassportStatus, Long> byStatus = new EnumMap<>(PassportStatus.class);
        for (PassportStatus s : PassportStatus.values()) {
            byStatus.put(s, all.stream().filter(p -> p.status() == s).count());
        }
        Map<String, List<Passport>> byStore = new TreeMap<>(
                all.stream().collect(Collectors.groupingBy(Passport::store)));

        return new SubjectLineage(subject.id(), subject.externalRef(), subject.status().name(),
                all.size(), byStatus, byStore, mermaid(all));
    }

    /** "Whose data is inside this copy?" */
    public CopyOccupants occupants(String store, String locator) {
        requireStore(store);
        List<Passport> inside = passports.findByCopy(store, locator);
        Map<UUID, String> refs = subjects.findAllById(inside.stream().map(Passport::subjectId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Subject::id, Subject::externalRef));      // one question, not one per person
        List<Occupant> occupants = inside.stream()
                .map(p -> new Occupant(p.subjectId(), refs.getOrDefault(p.subjectId(), "?"), p.id(), p.status()))
                .toList();
        return new CopyOccupants(store, locator, occupants);
    }

    /** Everything made from one copy, at any depth. */
    public List<Descendant> descendants(UUID passportId) {
        passports.findById(passportId).orElseThrow(() -> new LineageExceptions.PassportNotFound(List.of(passportId)));
        return passports.descendants(passportId).entrySet().stream()
                .map(e -> new Descendant(e.getValue(), e.getKey()))
                .toList();
    }

    /** Called right after crypto-shredding. Returns how many copies became NEUTRALIZED. */
    @Transactional
    public int neutralizeCryptoShredded(UUID subjectId) {
        return passports.neutralizeCryptoShredded(subjectId);
    }

    /** This person's still-readable copies in one store. */
    public List<Passport> liveCopies(UUID subjectId, String store) {
        requireSubject(subjectId);
        requireStore(store);
        return passports.findLive(subjectId, store);
    }

    @Transactional
    public int markErased(Collection<UUID> passportIds) {
        return passports.markErased(passportIds);
    }

    /** A whole copy is gone (e.g. a backup file), so every person's passport for it is ERASED. */
    @Transactional
    public int markErasedCopies(String store, Collection<String> locators) {
        requireStore(store);
        return passports.markErasedCopies(store, locators);
    }

    public int countLive(UUID subjectId) {
        return passports.countLive(subjectId);
    }

    private Passport insert(UUID subjectId, String store, String locator, String purpose,
                            PassportKind kind, List<UUID> parents) {
        if (passports.liveCopyExists(subjectId, store, locator)) {
            throw new LineageExceptions.CopyAlreadyRegistered(subjectId, store, locator);
        }
        Passport passport = new Passport(UUID.randomUUID(), subjectId, store, locator, purpose,
                kind, PassportStatus.LIVE, List.copyOf(parents), null, null);
        passports.insert(passport);
        return passports.findById(passport.id()).orElse(passport);
    }

    private Subject requireSubject(UUID subjectId) {
        return subjects.findById(subjectId).orElseThrow(() -> new SubjectExceptions.NotFound(subjectId));
    }

    private void requireStore(String store) {
        stores.find(store).orElseThrow(() -> new LineageExceptions.UnknownStore(store));
    }

    /** A Mermaid flowchart of one person's copies: paste it into any Markdown viewer. */
    static String mermaid(List<Passport> all) {
        StringBuilder out = new StringBuilder("flowchart LR\n");
        Set<UUID> ids = all.stream().map(Passport::id).collect(Collectors.toSet());
        for (Passport p : all) {
            out.append("  ").append(node(p.id()))
                    .append("[\"").append(p.store()).append("<br/>").append(shortLocator(p.locator()))
                    .append("<br/>").append(p.status()).append("\"]:::").append(p.status().name().toLowerCase())
                    .append('\n');
        }
        for (Passport p : all) {
            for (UUID parent : p.derivedFrom()) {
                if (ids.contains(parent)) {
                    out.append("  ").append(node(parent)).append(" --> ").append(node(p.id())).append('\n');
                }
            }
        }
        out.append("  classDef live fill:#FCEBEB,stroke:#A32D2D\n");
        out.append("  classDef neutralized fill:#EFEFEF,stroke:#5E5E5E\n");
        out.append("  classDef erased fill:#EAF3DE,stroke:#3B6D11\n");
        return out.toString();
    }

    private static String node(UUID id) {
        return "n" + id.toString().substring(0, 8);
    }

    private static String shortLocator(String locator) {
        String safe = locator.replace("\"", "'");
        return safe.length() <= 28 ? safe : safe.substring(0, 25) + "...";
    }
}
