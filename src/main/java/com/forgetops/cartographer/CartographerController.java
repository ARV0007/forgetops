package com.forgetops.cartographer;

import com.forgetops.cartographer.CartographerModel.AdoptResult;
import com.forgetops.cartographer.CartographerModel.DiscoveredLocation;
import com.forgetops.cartographer.CartographerModel.Shadow;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 *   POST /api/v1/cartographer/discover        look at every unregistered table and file (LLM + regex)
 *   GET  /api/v1/cartographer/locations       the verdicts so far
 *   GET  /api/v1/subjects/{id}/shadows        copies of this person that no passport tracks (read-only)
 *   POST /api/v1/subjects/{id}/shadows/adopt  give them DISCOVERED passports (the saga does this too)
 */
@RestController
public class CartographerController {

    private final Cartographer cartographer;

    public CartographerController(Cartographer cartographer) {
        this.cartographer = cartographer;
    }

    @PostMapping("/api/v1/cartographer/discover")
    public List<DiscoveredLocation> discover() {
        return cartographer.discover();
    }

    @GetMapping("/api/v1/cartographer/locations")
    public List<DiscoveredLocation> locations() {
        return cartographer.locations();
    }

    @GetMapping("/api/v1/subjects/{id}/shadows")
    public List<Shadow> shadows(@PathVariable("id") UUID subjectId) {
        return cartographer.hunt(subjectId);
    }

    @PostMapping("/api/v1/subjects/{id}/shadows/adopt")
    public AdoptResult adopt(@PathVariable("id") UUID subjectId) {
        return cartographer.adopt(subjectId, cartographer.hunt(subjectId));
    }
}
