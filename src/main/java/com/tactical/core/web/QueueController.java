package com.tactical.core.web;

import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.QueueRequest;
import com.tactical.core.api.Dtos.QueueRunResult;
import com.tactical.core.service.QueueService;
import java.util.List;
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
 * Queues: a prompt and a list of strings, run as one model call per string. POST /api/queue defines
 * one, POST /api/queue/{id}/run activates it, and every run is readable afterwards.
 */
@RestController
@RequestMapping("/api/queue")
public class QueueController {

    private final QueueService queues;

    /** Wires the queue service. */
    public QueueController(QueueService queues) {
        this.queues = queues;
    }

    /** POST /api/queue - create or replace a queue from a name, a prompt and a list of strings. */
    @PostMapping
    public Map<String, Object> create(@RequestBody QueueRequest request) {
        return queues.save(request);
    }

    /** GET /api/queue - every queue, newest change first. */
    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(defaultValue = "50") int limit) {
        return queues.list(limit);
    }

    /** GET /api/queue/{id} - one queue, 404 when nothing is stored under that id. */
    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable String id) {
        return queues.find(id).orElseThrow(() -> new ApiException(404, "Unknown queue: " + id));
    }

    /** POST /api/queue/{id}/run - run every string in the queue and answer with each result. */
    @PostMapping("/{id}/run")
    public QueueRunResult run(@PathVariable String id) {
        return queues.run(id);
    }

    /** GET /api/queue/{id}/runs - the stored runs of that queue, newest first. */
    @GetMapping("/{id}/runs")
    public List<Map<String, Object>> runs(@PathVariable String id, @RequestParam(defaultValue = "20") int limit) {
        return queues.runs(id, limit);
    }

    /** DELETE /api/queue/{id} - remove a queue; the runs it already made stay in the log. */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        if (!queues.delete(id)) {
            throw new ApiException(404, "Unknown queue: " + id);
        }
        return Map.of("id", id, "deleted", true);
    }
}
