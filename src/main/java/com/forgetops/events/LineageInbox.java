package com.forgetops.events;

import com.forgetops.events.InboxRepository.Position;
import com.forgetops.events.LineageEvent.Malformed;
import com.forgetops.lineage.LineageExceptions;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectExceptions;
import com.forgetops.subject.SubjectService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;

/**
 * Day 17: turns one Kafka message into its effect, exactly once.
 *
 * Kafka delivers at least once: after a crash the same message comes again. So the event's id and its effect
 * are written in ONE database transaction. Second delivery: the id is already there, nothing happens.
 * "Exactly once" is never about the delivery. It's about the effect.
 */
@Service
public class LineageInbox {

    public enum Outcome { APPLIED, DUPLICATE, REJECTED }

    private static final Logger log = LoggerFactory.getLogger(LineageInbox.class);

    private final InboxRepository repo;
    private final LineageService lineage;
    private final SubjectService subjects;
    private final TransactionOperations tx;

    public LineageInbox(InboxRepository repo, LineageService lineage, SubjectService subjects, TransactionOperations tx) {
        this.repo = repo;
        this.lineage = lineage;
        this.subjects = subjects;
        this.tx = tx;
    }

    /**
     * A message that can never be applied is put aside, so it can't block the ones behind it. Anything else
     * that goes wrong (the database is down) is thrown: the caller keeps its place and tries again.
     */
    public Outcome receive(String message, Position at) {
        LineageEvent event;
        try {
            event = LineageEvent.parse(message);
        } catch (Malformed e) {
            return reject(at, e.subjectId(), e.getMessage());
        }
        try {
            return tx.execute(status -> apply(event, at));
        } catch (LineageExceptions.UnknownStore e) {
            return reject(at, event.subjectId(), "Unknown store");
        } catch (SubjectExceptions.NotFound e) {
            return reject(at, event.subjectId(), "Unknown person");
        }
    }

    private Outcome apply(LineageEvent e, Position at) {
        boolean late = e.type() == LineageEvent.Type.COPY_CREATED && subjects.get(e.subjectId()).hasBeenShredded();
        if (!repo.claim(e, at, late)) {
            log.info("Event {} was delivered again; nothing to do", e.eventId());
            return Outcome.DUPLICATE;
        }
        if (e.type() == LineageEvent.Type.COPY_DELETED) {
            lineage.markErasedCopies(e.store(), List.of(e.locator()));
            return Outcome.APPLIED;
        }
        boolean known = lineage.occupants(e.store(), e.locator()).subjects().stream()
                .anyMatch(o -> o.subjectId().equals(e.subjectId()));
        if (known) {                        // e.g. the Cartographer found the copy before its event arrived
            lineage.adopt(e.subjectId(), e.store(), e.locator(), e.purpose());
        } else {
            lineage.recordOriginal(e.subjectId(), e.store(), e.locator(), e.purpose());
        }
        if (late) {
            log.warn("LATE COPY: {} was already forgotten, but {} {} was just made. It needs a new erasure", e.subjectId(),
                    e.store(), e.locator());
        }
        return Outcome.APPLIED;
    }

    private Outcome reject(Position at, java.util.UUID subjectId, String why) {
        repo.bury(at, subjectId, why);
        log.warn("Kafka message {}-{}@{} put aside: {}", at.topic(), at.partition(), at.offset(), why);
        return Outcome.REJECTED;
    }
}
