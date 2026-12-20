package com.forgetops.lineage;

import com.forgetops.lineage.LineageModel.DataStore;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageViews.CopyOccupants;
import com.forgetops.lineage.LineageViews.Descendant;
import com.forgetops.lineage.LineageViews.DeriveRequest;
import com.forgetops.lineage.LineageViews.RegisterCopyRequest;
import com.forgetops.lineage.LineageViews.SubjectLineage;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class LineageController {

    private final LineageService lineage;
    private final StoreRepository stores;

    public LineageController(LineageService lineage, StoreRepository stores) {
        this.lineage = lineage;
        this.stores = stores;
    }

    @GetMapping("/stores")
    public List<DataStore> stores() {
        return stores.findAll();
    }

    @PostMapping("/passports")
    public ResponseEntity<Passport> registerCopy(@Valid @RequestBody RegisterCopyRequest req) {
        Passport p = lineage.recordOriginal(req.subjectId(), req.store(), req.locator(), req.purpose());
        return ResponseEntity.status(201).body(p);
    }

    @PostMapping("/passports/derive")
    public ResponseEntity<List<Passport>> derive(@Valid @RequestBody DeriveRequest req) {
        return ResponseEntity.status(201)
                .body(lineage.derive(req.store(), req.locator(), req.purpose(), req.sourcePassportIds()));
    }

    @GetMapping("/passports/{id}/descendants")
    public List<Descendant> descendants(@PathVariable("id") UUID id) {
        return lineage.descendants(id);
    }

    @GetMapping("/subjects/{id}/lineage")
    public SubjectLineage lineage(@PathVariable("id") UUID id) {
        return lineage.lineage(id);
    }

    /** Same map as plain Mermaid text, ready to paste into GitHub or mermaid.live. */
    @GetMapping(value = "/subjects/{id}/lineage.mmd", produces = MediaType.TEXT_PLAIN_VALUE)
    public String lineageMermaid(@PathVariable("id") UUID id) {
        return lineage.lineage(id).mermaid();
    }

    @GetMapping("/copies")
    public CopyOccupants occupants(@RequestParam("store") String store, @RequestParam("locator") String locator) {
        return lineage.occupants(store, locator);
    }
}
