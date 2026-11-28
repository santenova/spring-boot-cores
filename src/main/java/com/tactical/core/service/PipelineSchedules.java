package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * A schedule per pipeline. The schedule is a field of the pipeline document itself - enabled, how
 * often, the query it runs and when it runs next - so nothing about a pipeline lives anywhere but
 * in its own document. Every run is stored in knowledge_pipeline_runs with a diff against the run
 * before it: the hits it found, whether it still answers, and whether the answer moved.
 */
@Service
public class PipelineSchedules {

    /** One document per run, beside the pipelines it runs. */
    public static final String INDEX = "knowledge_pipeline_runs";

    /** A run never repeats faster than this, however small the interval it is given. */
    private static final long MIN_EVERY_MS = 60000L;

    /** The interval a schedule gets when it names none: fifteen minutes. */
    private static final long DEFAULT_EVERY_MS = 900000L;

    private static final Logger log = LoggerFactory.getLogger(PipelineSchedules.class);

    private final EsClient es;
    private final ObjectMapper mapper;
    private final PipelineService pipelines;
    private final PipelineRunner runner;

    /** Wires the cluster, the store the definitions live in and the runner that executes them. */
    public PipelineSchedules(EsClient es, ObjectMapper mapper, PipelineService pipelines, PipelineRunner runner) {
        this.es = es;
        this.mapper = mapper;
        this.pipelines = pipelines;
        this.runner = runner;
    }

    /** The run index, created on first use with the fields a listing sorts and filters on. */
    public void ensureIndex() {
        if (es.raw("HEAD", "/" + EsClient.enc(INDEX), null).status() == 200) {
            return;
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("pipeline_id", Map.of("type", "keyword"));
        properties.put("name", Map.of("type", "text"));
        properties.put("query", Map.of("type", "text"));
        properties.put("ok", Map.of("type", "boolean"));
        properties.put("hits", Map.of("type", "long"));
        properties.put("tookMs", Map.of("type", "long"));
        properties.put("steps", Map.of("type", "integer"));
        properties.put("started", Map.of("type", "date"));
        properties.put("finished", Map.of("type", "date"));
        properties.put("error", Map.of("type", "text"));
        properties.put("diff", Map.of("type", "object", "enabled", false));
        properties.put("result", Map.of("type", "object", "enabled", false));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("settings", Map.of("number_of_shards", 1, "number_of_replicas", 0));
        body.put("mappings", Map.of("properties", properties));
        EsClient.EsResponse response = es.raw("PUT", "/" + EsClient.enc(INDEX), body);
        if (!response.ok() && !EsClient.reason(response.body()).contains("already_exists")) {
            throw new ApiException(response.status(),
                    "Could not create " + INDEX + ": " + EsClient.reason(response.body()));
        }
    }

    /**
     * Defines the schedule of one pipeline: enabled, everyMs (a minute at the least), the query the
     * run uses, and optionally the model and persona it runs as. The first run is due one interval
     * from now, so a schedule that is switched on never fires the moment it is stored.
     */
    public Map<String, Object> define(String pipelineId, Map<String, Object> body) {
        Map<String, Object> pipeline = pipelines.get(pipelineId);
        Map<String, Object> request = body == null ? Map.of() : body;
        Map<String, Object> current = map(pipeline.get("schedule"));
        Map<String, Object> schedule = new LinkedHashMap<>(current);
        boolean enabled = request.get("enabled") instanceof Boolean given ? given : Boolean.TRUE;
        long everyMs = request.get("everyMs") instanceof Number given
                ? Math.max(given.longValue(), MIN_EVERY_MS)
                : everyMs(schedule);
        schedule.put("enabled", enabled);
        schedule.put("everyMs", everyMs);
        String query = text(request.get("query"));
        schedule.put("query", query.isBlank() ? text(current.get("query")) : query);
        if (!text(request.get("model")).isBlank()) {
            schedule.put("model", text(request.get("model")));
        }
        if (!text(request.get("persona")).isBlank()) {
            schedule.put("persona", text(request.get("persona")));
        }
        if (text(current.get("created")).isBlank()) {
            schedule.put("created", Instant.now().toString());
        }
        schedule.put("nextRun", enabled ? System.currentTimeMillis() + everyMs : 0L);
        patchSchedule(pipelineId, schedule);
        return schedule;
    }

    /** Switches one pipeline's schedule off; the runs it already made stay. */
    public Map<String, Object> remove(String pipelineId) {
        Map<String, Object> pipeline = pipelines.get(pipelineId);
        Map<String, Object> schedule = new LinkedHashMap<>(map(pipeline.get("schedule")));
        schedule.put("enabled", false);
        schedule.put("nextRun", 0L);
        patchSchedule(pipelineId, schedule);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pipeline", pipelineId);
        out.put("enabled", false);
        return out;
    }

    /**
     * The timer. Every tick runs the pipelines whose schedule is due, one after another, and each
     * run is stored with its diff. A tick that cannot read the schedules, and a run that fails, are
     * both logged rather than thrown: the timer must survive whatever the cluster does.
     */
    @Scheduled(fixedDelayString = "${tactical.pipeline.schedule.tick-ms:30000}",
            initialDelayString = "${tactical.pipeline.schedule.initial-delay-ms:30000}")
    public void tick() {
        List<Map<String, Object>> due;
        try {
            due = due();
        } catch (RuntimeException error) {
            log.warn("Pipeline schedule tick skipped: {}", error.getMessage());
            return;
        }
        for (Map<String, Object> row : due) {
            runOne(row);
        }
    }

    /** The pipelines whose schedule is due, each with the schedule that made it due. */
    private List<Map<String, Object>> due() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 100);
        body.put("query", Map.of("bool", Map.of("must", List.of(
                Map.of("term", Map.of("schedule.enabled", true)),
                Map.of("range", Map.of("schedule.nextRun", Map.of("lte", System.currentTimeMillis())))))));
        body.put("_source", List.of("id", "name", "schedule"));
        EsClient.EsResponse response = es.raw("POST", "/" + PipelineService.PIPELINE_INDEX + "/_search", body);
        List<Map<String, Object>> rows = new ArrayList<>();
        if (!response.ok()) {
            return rows;
        }
        JsonNode json = es.require(response, "Pipeline schedules");
        for (JsonNode hit : json.path("hits").path("hits")) {
            rows.add(map(hit.path("_source")));
        }
        return rows;
    }

    /** Runs one due pipeline, stores the run with its diff and moves the schedule to its next slot. */
    private void runOne(Map<String, Object> row) {
        String id = text(row.get("id"));
        Map<String, Object> schedule = map(row.get("schedule"));
        String query = text(schedule.get("query"));
        Map<String, Object> run = new LinkedHashMap<>();
        String name = text(row.get("name"));
        try {
            Map<String, Object> pipeline = pipelines.get(id);
            name = text(pipeline.get("name"));
            if (query.isBlank()) {
                query = name;
            }
            Map<String, Object> input = new LinkedHashMap<>();
            input.put("query", query);
            if (!text(schedule.get("model")).isBlank()) {
                input.put("model", text(schedule.get("model")));
            }
            if (!text(schedule.get("persona")).isBlank()) {
                input.put("persona", text(schedule.get("persona")));
            }
            run = runner.run(pipeline, input);
        } catch (RuntimeException error) {
            log.warn("Scheduled run of {} failed: {}", id, error.getMessage());
            run.put("ok", false);
            run.put("error", String.valueOf(error.getMessage()));
            run.put("steps", List.of());
            run.put("startedAt", Instant.now().toString());
            run.put("finishedAt", Instant.now().toString());
        }
        store(id, name, query, run, schedule);
    }

    /** One run document, diffed against the run before it, then the schedule's next slot. */
    private void store(String pipelineId, String name, String query, Map<String, Object> run,
                       Map<String, Object> schedule) {
        Map<String, Object> previous = previous(pipelineId);
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", "run_" + Instant.now().toEpochMilli() + "_" + pipelineId);
        doc.put("pipeline_id", pipelineId);
        doc.put("name", name);
        doc.put("query", query);
        doc.put("ok", Boolean.TRUE.equals(run.get("ok")));
        doc.put("hits", number(run.get("hits")));
        doc.put("tookMs", number(run.get("tookMs")));
        doc.put("steps", run.get("steps") instanceof List<?> steps ? steps.size() : 0);
        doc.put("started", text(run.get("startedAt")).isBlank() ? Instant.now().toString()
                : text(run.get("startedAt")));
        doc.put("finished", text(run.get("finishedAt")).isBlank() ? Instant.now().toString()
                : text(run.get("finishedAt")));
        doc.put("error", run.get("error"));
        doc.put("diff", diff(previous, run));
        doc.put("result", run.get("result"));
        EsClient.EsResponse response = es.raw("PUT",
                "/" + EsClient.enc(INDEX) + "/_doc/" + EsClient.enc(String.valueOf(doc.get("id"))) + "?refresh=true",
                doc);
        if (!response.ok()) {
            log.warn("Pipeline run write failed (HTTP {})", response.status());
        }
        long everyMs = everyMs(schedule);
        Map<String, Object> next = new LinkedHashMap<>(schedule);
        next.put("lastRun", Instant.now().toString());
        next.put("lastOk", Boolean.TRUE.equals(run.get("ok")));
        next.put("nextRun", System.currentTimeMillis() + everyMs);
        try {
            patchSchedule(pipelineId, next);
        } catch (RuntimeException error) {
            log.warn("Could not move the schedule of {}: {}", pipelineId, error.getMessage());
        }
    }

    /** What changed between one run and the one before it: the counts, the status, the answer. */
    private static Map<String, Object> diff(Map<String, Object> previous, Map<String, Object> run) {
        Map<String, Object> diff = new LinkedHashMap<>();
        if (previous == null) {
            diff.put("first", true);
            diff.put("same", false);
            diff.put("changes", List.of());
            return diff;
        }
        List<String> changes = new ArrayList<>();
        boolean okBefore = Boolean.TRUE.equals(previous.get("ok"));
        boolean okNow = Boolean.TRUE.equals(run.get("ok"));
        if (okBefore != okNow) {
            changes.add("ok " + okBefore + " -> " + okNow);
        }
        long hitsBefore = number(previous.get("hits"));
        long hitsNow = number(run.get("hits"));
        if (hitsBefore != hitsNow) {
            changes.add("hits " + hitsBefore + " -> " + hitsNow);
        }
        long msBefore = number(previous.get("tookMs"));
        long msNow = number(run.get("tookMs"));
        if (msBefore > 0 && msNow > 0 && Math.abs(msNow - msBefore) * 100 / msBefore >= 25) {
            changes.add("tookMs " + msBefore + " -> " + msNow);
        }
        if (!answer(previous).equals(answer(run))) {
            changes.add("answer changed");
        }
        diff.put("first", false);
        diff.put("same", changes.isEmpty());
        diff.put("changes", changes);
        diff.put("previous", previous.get("id"));
        return diff;
    }

    /** The answer of a run, or an empty string when its last step produced none. */
    private static String answer(Map<String, Object> run) {
        Object result = run == null ? null : run.get("result");
        if (result instanceof Map<?, ?> map) {
            Object answer = map.get("answer");
            return answer == null ? "" : String.valueOf(answer);
        }
        return "";
    }

    /** The newest stored run of one pipeline, or null when it never ran. */
    private Map<String, Object> previous(String pipelineId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 1);
        body.put("query", Map.of("term", Map.of("pipeline_id", pipelineId)));
        body.put("sort", List.of(Map.of("started", Map.of("order", "desc", "unmapped_type", "date"))));
        EsClient.EsResponse response = es.raw("POST", "/" + EsClient.enc(INDEX) + "/_search", body);
        if (!response.ok()) {
            return null;
        }
        JsonNode json = es.require(response, "Pipeline runs");
        JsonNode hits = json.path("hits").path("hits");
        return hits.isEmpty() ? null : map(hits.get(0).path("_source"));
    }

    /** The stored runs, newest first: one pipeline's when it is named, every pipeline's otherwise. */
    public Map<String, Object> runs(String pipelineId, int limit) {
        ensureIndex();
        int size = Math.max(1, Math.min(limit, 100));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", size);
        body.put("query", pipelineId == null || pipelineId.isBlank()
                ? Map.of("match_all", Map.of())
                : Map.of("term", Map.of("pipeline_id", pipelineId)));
        body.put("sort", List.of(Map.of("started", Map.of("order", "desc", "unmapped_type", "date"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("index", INDEX);
        out.put("pipeline", pipelineId == null ? "" : pipelineId);
        List<Map<String, Object>> rows = new ArrayList<>();
        EsClient.EsResponse response = es.raw("POST", "/" + EsClient.enc(INDEX) + "/_search", body);
        if (response.ok()) {
            JsonNode json = es.require(response, "Pipeline runs");
            for (JsonNode hit : json.path("hits").path("hits")) {
                rows.add(map(hit.path("_source")));
            }
        }
        out.put("count", rows.size());
        out.put("runs", rows);
        return out;
    }

    /** Writes the schedule onto the pipeline document itself, so the definition stays in one place. */
    private void patchSchedule(String pipelineId, Map<String, Object> schedule) {
        EsClient.EsResponse response = es.raw("POST",
                "/" + PipelineService.PIPELINE_INDEX + "/_update/" + EsClient.enc(pipelineId) + "?refresh=true",
                Map.of("doc", Map.of("schedule", schedule)));
        if (!response.ok()) {
            throw new ApiException(response.status(),
                    "Could not store the schedule of " + pipelineId + ": " + EsClient.reason(response.body()));
        }
    }

    /** The interval of a schedule, floored at a minute and defaulted to fifteen. */
    private static long everyMs(Map<String, Object> schedule) {
        Object value = schedule == null ? null : schedule.get("everyMs");
        long every = value instanceof Number given ? given.longValue() : DEFAULT_EVERY_MS;
        return Math.max(every, MIN_EVERY_MS);
    }

    /** A number as a long, with null and anything that is not a number read as zero. */
    private static long number(Object value) {
        return value instanceof Number given ? given.longValue() : 0L;
    }

    /** A field read as text, with null and a missing field both empty. */
    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** One JSON object as a mutable map, and anything else as an empty one. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> map(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull()
                ? new LinkedHashMap<>()
                : mapper.convertValue(node, Map.class);
    }

    /** A stored field as a map, and anything else as an empty one. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> given
                ? new LinkedHashMap<>((Map<String, Object>) given)
                : new LinkedHashMap<>();
    }
}
