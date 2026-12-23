package com.forgetops.counsel;

import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.lineage.LineageExceptions;
import com.forgetops.lineage.StoreRepository;
import com.forgetops.subject.SubjectService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Legal holds: "keep everything about this person in these stores, whatever anyone asks, until
 * the case is closed". A hold is DATA placed by a person (legal team), not a rule in the policy,
 * and it beats every rule. Placing or releasing one publishes HoldsChanged, so an erasure that is
 * waiting for the hold wakes up by itself.
 */
@Service
public class LegalHoldService {

    /** Thrown for a hold id that doesn't exist (404). */
    public static class NoSuchHold extends RuntimeException {
        public NoSuchHold(UUID id) {
            super("No legal hold " + id);
        }
    }

    /** Published whenever a hold for this person is placed or released. */
    public record HoldsChanged(UUID subjectId) {
    }

    private final LegalHoldRepository repository;
    private final SubjectService subjects;
    private final StoreRepository stores;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    @Autowired
    public LegalHoldService(LegalHoldRepository repository, SubjectService subjects, StoreRepository stores,
                            ApplicationEventPublisher events) {
        this(repository, subjects, stores, events, Clock.systemUTC());
    }

    LegalHoldService(LegalHoldRepository repository, SubjectService subjects, StoreRepository stores,
                     ApplicationEventPublisher events, Clock clock) {
        this.repository = repository;
        this.subjects = subjects;
        this.stores = stores;
        this.events = events;
        this.clock = clock;
    }

    /** stores empty = every store. */
    public LegalHold place(UUID subjectId, List<String> heldStores, String caseRef, String reason, String placedBy) {
        subjects.get(subjectId);                          // 404 for an unknown person
        if (caseRef == null || caseRef.isBlank() || placedBy == null || placedBy.isBlank()) {
            throw new IllegalArgumentException("A legal hold needs a case reference and who placed it");
        }
        List<String> list = heldStores == null ? List.of() : List.copyOf(heldStores);
        for (String store : list) {
            if (stores.find(store).isEmpty()) {
                throw new LineageExceptions.UnknownStore(store);
            }
        }
        LegalHold hold = new LegalHold(UUID.randomUUID(), subjectId, list, caseRef, reason == null ? "" : reason,
                placedBy, Instant.now(clock), null, null);
        repository.insert(hold);
        events.publishEvent(new HoldsChanged(subjectId));
        return hold;
    }

    /** Releasing an already released hold changes nothing and is not an error. */
    public LegalHold release(UUID holdId, String by) {
        if (by == null || by.isBlank()) {
            throw new IllegalArgumentException("Say who releases the hold");
        }
        LegalHold hold = repository.find(holdId).orElseThrow(() -> new NoSuchHold(holdId));
        if (repository.release(holdId, by, Instant.now(clock)) > 0) {
            events.publishEvent(new HoldsChanged(hold.subjectId()));
        }
        return repository.find(holdId).orElseThrow();
    }

    public List<LegalHold> all(UUID subjectId) {
        return repository.findBySubject(subjectId);
    }

    public List<LegalHold> active(UUID subjectId) {
        return repository.findBySubject(subjectId).stream().filter(LegalHold::active).toList();
    }

    /** Is any of these stores frozen for her right now? (anyStore = true: is anything frozen at all?) */
    public boolean freezes(UUID subjectId, List<String> storesToTouch, boolean anyStore) {
        List<LegalHold> active = active(subjectId);
        if (anyStore) {
            return !active.isEmpty();
        }
        return active.stream().anyMatch(h -> storesToTouch.stream().anyMatch(h::covers));
    }
}
