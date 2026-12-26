package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.QueueItemResult;
import com.tactical.core.api.Dtos.QueueRequest;
import com.tactical.core.api.Dtos.QueueRunResult;
import com.tactical.core.config.TacticalProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * A queue is a prompt and a list of strings: one model call per string, with the prompt in front of
 * it. The definition lives in knowledge_queues under the slug of its name, so a queue named
 * summary-creation is created by POST /api/queue and activated by POST /api/queue/summary-creation/run.
 * Every run is written to knowledge_queue_runs with the answer each string got, so a run can be read
 * back after the fact instead of existing only in the response.
 */
@Service
public class QueueService {

    /** The queues themselves, and the log of every run of one. */
    public static final String INDEX = "knowledge_queues";
    public static final String RUN_INDEX = "knowledge_queue_runs";

    /** A queue holds at most this many strings, so one call cannot run for hours by accident. */
    private static final int MAX_ITEMS = 500;
    private static final int MAX_RUNS = 100;

    private final EsClient es;
    private final OllamaClient ollama;
    private final ObjectMapper mapper;
    private final TacticalProperties props;

    /** Wires the cluster, the model client and the configured chat model a run falls back to. */
    public QueueService(EsClient es, OllamaClient ollama, ObjectMapper mapper, TacticalProperties props) {
        this.es = es;
        this.ollama = ollama;
        this.mapper = mapper;
        this.props = props;
    }

    /**
     * Creates or replaces a queue from a name, a prompt and the strings to run it over. The id is
     * the slug of the name, so posting the same name again updates that queue instead of adding a
     * second one, and the id is what the run address names.
     */
    public Map<String, Object> save(QueueRequest request) {
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isEmpty()) {
            throw new ApiException(400, "A queue name is required");
        }
        String prompt = request.prompt() == null ? "" : request.prompt().trim();
        if (prompt.isEmpty()) {
            throw new ApiException(400, "A prompt is required");
        }
        List<String> items = new ArrayList<>();
        if (request.items() != null) {
            for (String item : request.items()) {
                String text = item == null ? "" : item.trim();
                if (!text.isEmpty()) {
                    items.add(text);
                }
            }
        }
        if (items.isEmpty()) {
            throw new ApiException(400, "At least one string is required in items");
        }
        if (items.size() > MAX_ITEMS) {
            throw new ApiException(400, "A queue holds at most " + MAX_ITEMS + " strings");
        }
        String id = slug(name);
        if (id.isEmpty()) {
            throw new ApiException(400, "A queue name needs at least one letter or digit");
        }

        Optional<Map<String, Object>> stored = find(id);
        long now = Instant.now().getEpochSecond();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", id);
        doc.put("name", name);
        doc.put("prompt", prompt);
        doc.put("model", model(request.model()));
        doc.put("items", items);
        doc.put("item_count", items.size());
        doc.put("created", stored.map(old -> old.get("created")).orElse(now));
        doc.put("updated", now);
        stored.ifPresent(old -> {
            if (old.get("last_run") != null) {
                doc.put("last_run", old.get("last_run"));
                doc.put("last_run_at", old.get("last_run_at"));
                doc.put("last_ok", old.get("last_ok"));
                doc.put("last_failed", old.get("last_failed"));
            }
        });
        write(doc);
        return doc;
    }

    /** Every queue, newest change first. An empty cluster answers an empty list. */
    public List<Map<String, Object>> list(int limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", Math.max(1, Math.min(limit, 100)));
        body.put("sort", List.of(Map.of("updated", Map.of("order", "desc"))));
        body.put("query", Map.of("match_all", Map.of()));
        EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", body);
        if (response.status() == 404) {
            return List.of();
        }
        es.require(response, "POST /" + INDEX + "/_search");
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode hit : response.body().path("hits").path("hits")) {
            out.add(source(hit));
        }
        return out;
    }

    /** One queue by its id, empty when nothing is stored under it. */
    public Optional<Map<String, Object>> find(String id) {
        EsClient.EsResponse response = es.raw("GET", path(id), null);
        if (response.status() == 404) {
            return Optional.empty();
        }
        es.require(response, "GET " + path(id));
        return Optional.of(source(response.body()));
    }

    /**
     * Runs the queue: every string is sent to the model with the stored prompt in front of it, one
     * call each, and the answers come back in the order the strings were given. A string that fails
     * does not stop the ones behind it - its own error is recorded and the run carries on, so one
     * bad call cannot cost a whole queue.
     */
    public QueueRunResult run(String id) {
        Map<String, Object> queue = find(id).orElseThrow(() -> new ApiException(404, "Unknown queue: " + id));
        String prompt = String.valueOf(queue.get("prompt"));
        String model = model(queue.get("model") == null ? null : String.valueOf(queue.get("model")));
        List<String> items = strings(queue.get("items"));

        long startedAt = Instant.now().getEpochSecond();
        long started = System.currentTimeMillis();
        List<QueueItemResult> results = new ArrayList<>();
        int ok = 0;
        int failed = 0;
        for (int i = 0; i < items.size(); i++) {
            String item = items.get(i);
            try {
                String answer = ollama.chat(user(prompt + "\n\n" + item), model, false).trim();
                results.add(new QueueItemResult(i + 1, item, answer, true, null));
                ok++;
            } catch (RuntimeException error) {
                results.add(new QueueItemResult(i + 1, item, null, false, error.getMessage()));
                failed++;
            }
        }
        long tookMs = System.currentTimeMillis() - started;

        String runId = "run_" + UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("id", runId);
        run.put("queue", id);
        run.put("name", queue.get("name"));
        run.put("model", model);
        run.put("items", items.size());
        run.put("ok", ok);
        run.put("failed", failed);
        run.put("took_ms", tookMs);
        run.put("started", startedAt);
        run.put("finished", Instant.now().getEpochSecond());
        run.put("results", results);
        writeRun(run);

        queue.put("last_run", runId);
        queue.put("last_run_at", startedAt);
        queue.put("last_ok", ok);
        queue.put("last_failed", failed);
        write(queue);

        return new QueueRunResult(id, runId, model, items.size(), ok, failed, tookMs, results);
    }

    /** The stored runs of one queue, newest first: what each string was answered, and when. */
    public List<Map<String, Object>> runs(String id, int limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", Math.max(1, Math.min(limit, MAX_RUNS)));
        body.put("sort", List.of(Map.of("started", Map.of("order", "desc"))));
        body.put("query", Map.of("term", Map.of("queue", id)));
        EsClient.EsResponse response = es.raw("POST", "/" + RUN_INDEX + "/_search", body);
        if (response.status() == 404) {
            return List.of();
        }
        es.require(response, "POST /" + RUN_INDEX + "/_search");
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode hit : response.body().path("hits").path("hits")) {
            out.add(source(hit));
        }
        return out;
    }

    /** Removes a queue; the runs it already made stay in the log. False when the id was unknown. */
    public boolean delete(String id) {
        EsClient.EsResponse response = es.raw("DELETE", path(id) + "?refresh=true", null);
        if (response.status() == 404) {
            return false;
        }
        es.require(response, "DELETE " + path(id));
        return "deleted".equals(response.body().path("result").asText());
    }

    /** The stored strings, in the order they were saved. */
    private static List<String> strings(Object stored) {
        List<String> out = new ArrayList<>();
        if (stored instanceof List<?> list) {
            for (Object item : list) {
                out.add(String.valueOf(item));
            }
        }
        return out;
    }

    /** The id of a queue: its name lowercased, with every run of punctuation as one hyphen. */
    private static String slug(String name) {
        StringBuilder out = new StringBuilder();
        for (char c : name.toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                out.append(c);
            } else if (out.length() > 0 && out.charAt(out.length() - 1) != '-') {
                out.append('-');
            }
        }
        String id = out.toString();
        while (id.endsWith("-")) {
            id = id.substring(0, id.length() - 1);
        }
        return id;
    }

    /** The model a run uses: the one the queue names, or the configured chat model. */
    private String model(String requested) {
        return requested == null || requested.isBlank() ? props.ollama().chatModel() : requested;
    }

    /** The single user message one string is sent as: the prompt, then the string itself. */
    private static List<Map<String, String>> user(String prompt) {
        return List.of(Map.of("role", "user", "content", prompt));
    }

    /** Writes a queue under its own id, readable on the next call. */
    private void write(Map<String, Object> doc) {
        String id = String.valueOf(doc.get("id"));
        es.require(es.raw("PUT", path(id) + "?refresh=true", doc), "PUT " + path(id));
    }

    /** Writes one run to the log under its own id. */
    private void writeRun(Map<String, Object> run) {
        String path = "/" + RUN_INDEX + "/_doc/" + EsClient.enc(String.valueOf(run.get("id")));
        es.require(es.raw("PUT", path + "?refresh=true", run), "PUT " + path);
    }

    /** The document path of one queue. */
    private String path(String id) {
        return "/" + INDEX + "/_doc/" + EsClient.enc(id);
    }

    /** The stored fields, whether the document arrived as _source or as a bare hit. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> source(JsonNode node) {
        JsonNode source = node.has("_source") ? node.path("_source") : node;
        return mapper.convertValue(source, Map.class);
    }
}
