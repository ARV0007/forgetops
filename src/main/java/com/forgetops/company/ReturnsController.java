package com.forgetops.company;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/** Day 17: the returns desk's API. Works with or without Kafka: announcements wait in the outbox. */
@RestController
@RequestMapping("/api/v1/company/returns")
public class ReturnsController {

    private final ReturnsDesk desk;

    public ReturnsController(ReturnsDesk desk) {
        this.desk = desk;
    }

    public record OpenReturn(@NotBlank @Size(max = 100) String customerRef, @NotBlank @Size(max = 64) String orderRef,
                             @NotBlank @Size(max = 1000) String reason, @NotBlank @Size(max = 300) String pickupAddress) {
    }

    @PostMapping
    public ResponseEntity<Map<String, UUID>> open(@Valid @RequestBody OpenReturn r) {
        return ResponseEntity.status(201).body(Map.of("id", desk.open(r.customerRef(), r.orderRef(), r.reason(), r.pickupAddress())));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> close(@PathVariable UUID id) {
        return desk.close(id) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }
}
