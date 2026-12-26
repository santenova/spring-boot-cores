package com.tactical.core.web;

import com.tactical.core.service.PersonaEvolution;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The genetic layer on its own address: GET /api/network/genomes reads back what it evolved - every
 * genome with its vital personas, its moderator, its division, its score and the three counters the
 * KPI is computed from - together with the settings it is running on. Nothing else calls it, so the
 * rest of the API stays unaware of the layer.
 */
@RestController
@RequestMapping("/api/network/genomes")
public class EvolutionController {

    private final PersonaEvolution evolution;

    /** Wires the layer the endpoint reads from. */
    public EvolutionController(PersonaEvolution evolution) {
        this.evolution = evolution;
    }

    @GetMapping
    /**
     * The settings and the stored genomes, best score first. fingerprint narrows the answer to one
     * persona pool; without it every pool is listed.
     */
    public Map<String, Object> genomes(@RequestParam(name = "fingerprint", required = false) String fingerprint,
                                       @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return evolution.list(fingerprint, limit);
    }
}
