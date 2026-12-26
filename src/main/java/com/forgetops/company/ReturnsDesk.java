package com.forgetops.company;

import com.forgetops.company.ReturnsRepository.ReturnRequest;
import com.forgetops.events.LineageEvent;
import com.forgetops.events.LineageEvent.Type;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;
import java.util.UUID;

/**
 * Day 17: a second system of the shop, the returns desk. It never calls ForgetOps when it saves something.
 *
 * Saving a row and telling ForgetOps are two writes to two systems. Crash between them, and a copy of
 * Priya's address exists that nobody will ever erase. So the desk writes both into its OWN database, in one
 * transaction: the row, and a note "tell ForgetOps about it" (the outbox). Either both exist or neither.
 * OutboxRelay delivers the notes, now or after the next restart.
 */
@Service
public class ReturnsDesk {

    public static final String STORE = "returns.requests";
    static final String PURPOSE = "delivery";

    private final ReturnsRepository repo;
    private final OutboxRepository outbox;
    private final ForgetOpsClient forgetOps;
    private final TransactionOperations tx;

    public ReturnsDesk(ReturnsRepository repo, OutboxRepository outbox, ForgetOpsClient forgetOps, TransactionOperations tx) {
        this.repo = repo;
        this.outbox = outbox;
        this.forgetOps = forgetOps;
        this.tx = tx;
    }

    public UUID open(String customerRef, String orderRef, String reason, String pickupAddress) {
        UUID person = forgetOps.ensureSubject(customerRef);      // an id for "who", asked once per customer; no copy yet
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            repo.insert(new ReturnRequest(id, customerRef, orderRef, reason, pickupAddress));
            announce(Type.COPY_CREATED, person, id);
        });
        return id;
    }

    /** The desk deletes a finished return itself, and says so. false: there is no such return. */
    public boolean close(UUID id) {
        ReturnRequest r = repo.all().stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
        if (r == null) {
            return false;
        }
        UUID person = forgetOps.ensureSubject(r.customerRef());
        tx.executeWithoutResult(status -> {
            if (repo.delete(List.of(id)) == 1) {
                announce(Type.COPY_DELETED, person, id);
            }
        });
        return true;
    }

    /** Keyed by person: Kafka keeps the order within a key, so "deleted" can't overtake "created". */
    private void announce(Type type, UUID person, UUID returnId) {
        LineageEvent e = new LineageEvent(UUID.randomUUID(), type, person, STORE, "return:" + returnId, PURPOSE);
        outbox.add(e.eventId(), person.toString(), e.toJson());
    }
}
