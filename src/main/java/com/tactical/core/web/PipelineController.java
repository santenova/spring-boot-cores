package com.tactical.core.web;

import com.tactical.core.service.PipelineComponents;
import com.tactical.core.service.PipelineRunner;
import com.tactical.core.service.PipelineService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pipelines as documents: list them, read one, create, update, delete, add a component, remove a
 * step, seed the samples, and run one into a single result JSON.
 */
@RestController
@RequestMapping("/api/pipeline")
public class PipelineController {

    private final PipelineService pipelines;
    private final PipelineRunner runner;

    /** Wires the store and the runner. */
    public PipelineController(PipelineService pipelines, PipelineRunner runner) {
        this.pipelines = pipelines;
        this.runner = runner;
    }

    @GetMapping
    /** Every stored pipeline, newest change first. */
    public Map<String, Object> list() {
        List<Map<String, Object>> found = pipelines.list();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("index", PipelineService.PIPELINE_INDEX);
        body.put("count", found.size());
        body.put("pipelines", found);
        return body;
    }

    @GetMapping("/components")
    /** The components a pipeline is built from, each with the endpoint it mirrors. */
    public Map<String, Object> components() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("index", PipelineService.PIPELINE_INDEX);
        body.put("stepTypes", List.of("search", "tagCounts", "rerank", "rag", "llm", "enhance",
                "expertise", "embedding"));
        body.put("placeholders", List.of("{{query}}", "{{hits}}", "{{tags}}", "{{input}}"));
        body.put("addTo", "POST /api/pipeline/{id}/steps with {\"component\": key} or "
                + "{\"endpoint\": \"POST /api/search\"}");
        body.put("components", PipelineComponents.all());
        return body;
    }

    @PostMapping("/seed")
    /** Writes the thirty sample pipelines; replace=true rewrites the ones already stored. */
    public Map<String, Object> seed(@RequestBody(required = false) Map<String, Object> body) {
        boolean replace = body != null && Boolean.TRUE.equals(body.get("replace"));
        return pipelines.seed(replace);
    }

    @GetMapping("/{id}")
    /** One pipeline, the whole JSON definition including every step. */
    public Map<String, Object> get(@PathVariable String id) {
        return pipelines.get(id);
    }

    @PostMapping
    /** Stores a new pipeline; the id comes from the body or from the name. */
    public Map<String, Object> create(@RequestBody Map<String, Object> body) {
        return pipelines.create(body);
    }

    @PutMapping("/{id}")
    /** Replaces name, description, tags, steps, persona or model, then validates the whole thing. */
    public Map<String, Object> update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return pipelines.update(id, body);
    }

    @DeleteMapping("/{id}")
    /** Removes a pipeline and confirms which id went. */
    public Map<String, Object> delete(@PathVariable String id) {
        return pipelines.delete(id);
    }

    @PostMapping("/{id}/steps")
    /** Adds a component or an endpoint call as the pipeline's next step. */
    public Map<String, Object> addStep(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return pipelines.addStep(id, body);
    }

    @DeleteMapping("/{id}/steps/{stepId}")
    /** Removes one step by its id. */
    public Map<String, Object> removeStep(@PathVariable String id, @PathVariable String stepId) {
        return pipelines.removeStep(id, stepId);
    }

    @PostMapping("/{id}/run")
    /**
     * Runs the pipeline: query is required, model and persona are optional defaults for every
     * step. The answer is one result JSON, ok false with the failing step's reason when a step
     * cannot run.
     */
    public Map<String, Object> run(@PathVariable String id,
                                   @RequestBody(required = false) Map<String, Object> input) {
        return runner.run(pipelines.get(id), input);
    }
}
