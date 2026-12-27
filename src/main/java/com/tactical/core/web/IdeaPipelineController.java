package com.tactical.core.web;

import com.tactical.core.service.IdeaPipeline;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The idea pipeline on its own address: the idea list of a prompt, the search over what a run
 * stored, and the expansion of every idea into its detail. The three stages are three calls, because
 * a hundred ideas, a search over them and a hundred plans are not one request: each one is stored as
 * it is written, and the ids it answers with are what the next stage is asked for.
 */
@RestController
@RequestMapping("/api/network/ideas")
public class IdeaPipelineController {

    private final IdeaPipeline ideas;

    /** Wires the pipeline the endpoints write through. */
    public IdeaPipelineController(IdeaPipeline ideas) {
        this.ideas = ideas;
    }

    /**
     * POST /api/network/ideas - the idea list of one prompt: count ideas (a hundred by default) in
     * batches of tactical.ideas.batch, each filed under a stable idea id with the run version of the
     * prompt and the evolution generation it belongs to. A rerun of the same prompt is a new run
     * version and the earlier ideas stay. from resumes a run that stopped early.
     */
    @PostMapping
    public Map<String, Object> generate(@RequestBody(required = false) Map<String, Object> body) {
        return ideas.generate(body == null ? Map.of() : body);
    }

    /**
     * POST /api/network/ideas/search - the ideas of one run that match a query: the nearest persona
     * routes it, its keywords are read, and the matches are filed as a search record carrying the
     * idea ids, the run version and the generation. engine=es-cli runs the same search through the
     * es-cli tool.
     */
    @PostMapping("/search")
    public Map<String, Object> search(@RequestBody(required = false) Map<String, Object> body) {
        return ideas.search(body == null ? Map.of() : body);
    }

    /**
     * POST /api/network/ideas/expand - every selected idea written out: a manifest, its requirements,
     * an action document and a plan of steps points (a hundred by default). An idea that already has
     * an expansion is skipped unless replace is true.
     */
    @PostMapping("/expand")
    public Map<String, Object> expand(@RequestBody(required = false) Map<String, Object> body) {
        return ideas.expand(body == null ? Map.of() : body);
    }

    /** GET /api/network/ideas - the records of the pipeline, filtered and newest first. */
    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String promptFingerprint,
                                    @RequestParam(required = false) Integer runVersion,
                                    @RequestParam(required = false) Integer generation,
                                    @RequestParam(required = false) String recordType,
                                    @RequestParam(required = false) String stage,
                                    @RequestParam(required = false) String ideaId,
                                    @RequestParam(required = false) String query,
                                    @RequestParam(required = false) Integer limit) {
        return ideas.list(promptFingerprint, runVersion, generation, recordType, stage, ideaId, query,
                limit);
    }

    /** GET /api/network/ideas/versions - every run version and generation of one prompt. */
    @GetMapping("/versions")
    public Map<String, Object> versions(@RequestParam(required = false) String prompt,
                                        @RequestParam(required = false) String promptFingerprint) {
        return ideas.versions(prompt, promptFingerprint);
    }

    /** GET /api/network/ideas/{id} - one idea with the run, the searches and the expansion. */
    @GetMapping("/{id}")
    public Map<String, Object> one(@PathVariable String id) {
        return ideas.one(id);
    }
}
