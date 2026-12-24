package com.forgetops.forensics;

import com.forgetops.forensics.GhostScanner.ScanReport;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/forensics")
public class ForensicsController {

    private final GhostScanner scanner;

    public ForensicsController(GhostScanner scanner) {
        this.scanner = scanner;
    }

    /**
     * @param evidence  folder name under forgetops.forensics.evidence-dir holding a raw disk copy
     * @param needles   exact strings to look for (phone, address...)
     * @param probeText optional: a message we suspect the person wrote; its embedding is searched for
     */
    public record GhostScanRequest(@NotBlank @Size(max = 41) String evidence,
                                   @Size(max = 50) List<@Size(max = 500) String> needles,
                                   @Size(max = 4000) String probeText) {
    }

    @PostMapping("/ghost-scan")
    public ScanReport ghostScan(@Valid @RequestBody GhostScanRequest request) {
        return scanner.scan(request.evidence(), request.needles(), request.probeText());
    }
}
