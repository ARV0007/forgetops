package com.forgetops.events;

import com.forgetops.events.InboxRepository.Counts;
import com.forgetops.events.InboxRepository.DeadLetter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Day 17: is the event pipeline healthy? Numbers and ids only. */
@RestController
@RequestMapping("/api/v1/lineage/events")
public class LineageEventsController {

    private final LineageCatchUp catchUp;
    private final InboxRepository inbox;

    public LineageEventsController(LineageCatchUp catchUp, InboxRepository inbox) {
        this.catchUp = catchUp;
        this.inbox = inbox;
    }

    /** lag null: Kafka didn't answer. late: copies made after their person was forgotten. */
    @GetMapping
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        Counts c = inbox.counts();
        out.put("enabled", catchUp.enabled());
        out.put("applied", c.applied());
        out.put("late", c.late());
        out.put("deadLetters", c.deadLetters());
        out.put("waitingToBeSent", catchUp.pending());
        Long lag = null;
        if (catchUp.enabled()) {
            try {
                lag = catchUp.lag();
            } catch (RuntimeException kafkaIsDown) {
                // reported as null
            }
        }
        out.put("lag", lag);
        return out;
    }

    @GetMapping("/dead-letters")
    public List<DeadLetter> deadLetters() {
        return inbox.deadLetters();
    }

    /** "I looked at it, and no copy is hidden behind it." Remembers who said so. */
    @PostMapping("/dead-letters/{id}/resolve")
    public ResponseEntity<Void> resolve(@PathVariable UUID id, Principal who) {
        return inbox.resolve(id, who.getName()) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }
}
