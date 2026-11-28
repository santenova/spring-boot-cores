package com.tactical.core.web;

import com.tactical.core.service.PipelineSchedules;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The schedules and the stored runs of the pipelines. A schedule lives on the pipeline document;
 * every run it makes is one document in knowledge_pipeline_runs with a diff against the run before
 * it, so a pipeline that is watched reports when its hits or its answer move.
 */
@RestController
@RequestMapping("/api/pipeline")
public class PipelineRunsController {

    private final PipelineSchedules schedules;

    /** Wires the schedule store and the runner behind it. */
    public PipelineRunsController(PipelineSchedules schedules) {
        this.schedules = schedules;
    }

    /** POST /api/pipeline/{id}/schedule - enabled, everyMs, query, optional model and persona. */
    @PostMapping("/{id}/schedule")
    public Map<String, Object> schedule(@PathVariable("id") String id,
                                        @RequestBody(required = false) Map<String, Object> body) {
        return schedules.define(id, body);
    }

    /** DELETE /api/pipeline/{id}/schedule - switches it off and keeps the runs it already made. */
    @DeleteMapping("/{id}/schedule")
    public Map<String, Object> unschedule(@PathVariable("id") String id) {
        return schedules.remove(id);
    }

    /** GET /api/pipeline/{id}/runs - that pipeline's runs, newest first, each with its diff. */
    @GetMapping("/{id}/runs")
    public Map<String, Object> runs(@PathVariable("id") String id,
                                    @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return schedules.runs(id, limit);
    }

    /** GET /api/pipeline/runs - the newest runs of every pipeline, newest first. */
    @GetMapping("/runs")
    public Map<String, Object> all(@RequestParam(name = "limit", defaultValue = "20") int limit) {
        return schedules.runs("", limit);
    }
}
