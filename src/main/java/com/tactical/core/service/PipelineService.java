package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Pipeline definitions as JSON documents in one Elasticsearch index. A pipeline is an ordered
 * list of steps, and the stored document is the whole definition: nothing about a pipeline lives
 * in memory, so a run can be replayed, edited one step at a time, and compared with the last one.
 */
@Service
public class PipelineService {

    /** Every definition lives here, one document per pipeline, its slug as the document id. */
    public static final String PIPELINE_INDEX = "knowledge_pipelines";

    /** The step types the runner executes; anything else is refused before it is stored. */
    public static final Set<String> STEP_TYPES =
            Set.of("search", "tagCounts", "rerank", "rag", "llm", "enhance", "expertise", "embedding",
                    "speedTest", "fileImport", "ingest");

    /** The three retrieval modes a search step may name. */
    private static final Set<String> MODES = Set.of("text", "knn", "hybrid");

    /** The fields an update may replace; everything else in a document is managed here. */
    private static final List<String> EDITABLE =
            List.of("name", "description", "tags", "steps", "persona", "model");

    private static final Logger log = LoggerFactory.getLogger(PipelineService.class);

    private final EsClient es;
    private final ObjectMapper mapper;

    /** Wires the cluster and the JSON mapper the stored documents are read with. */
    public PipelineService(EsClient es, ObjectMapper mapper) {
        this.es = es;
        this.mapper = mapper;
    }

    /**
     * The pipeline index, created on first use with the fields a query filters on typed. The
     * steps are left unmapped on purpose: a step carries whatever its type needs, so indexing
     * its inner fields would only reject a step shape nobody declared up front.
     */
    public void ensureIndex() {
        if (es.raw("HEAD", "/" + EsClient.enc(PIPELINE_INDEX), null).status() == 200) {
            return;
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("id", Map.of("type", "keyword"));
        properties.put("name", Map.of("type", "text", "fields", Map.of("keyword", Map.of("type", "keyword"))));
        properties.put("description", Map.of("type", "text"));
        properties.put("tags", Map.of("type", "keyword"));
        properties.put("steps", Map.of("type", "object", "enabled", false));
        properties.put("created", Map.of("type", "date"));
        properties.put("updated", Map.of("type", "date"));
        // The timer finds the due pipelines with a range query on nextRun, so the schedule is mapped
        // rather than left to the first document that carries one
        properties.put("schedule", Map.of("type", "object", "properties", Map.of(
                "enabled", Map.of("type", "boolean"),
                "everyMs", Map.of("type", "long"),
                "nextRun", Map.of("type", "long"),
                "query", Map.of("type", "text"),
                "model", Map.of("type", "keyword"),
                "persona", Map.of("type", "keyword"),
                "created", Map.of("type", "date"))));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("settings", Map.of("number_of_shards", 1, "number_of_replicas", 0));
        body.put("mappings", Map.of("properties", properties));
        EsClient.EsResponse response = es.raw("PUT", "/" + EsClient.enc(PIPELINE_INDEX), body);
        if (!response.ok() && !EsClient.reason(response.body()).contains("already_exists")) {
            throw new ApiException(response.status(),
                    "Could not create " + PIPELINE_INDEX + ": " + EsClient.reason(response.body()));
        }
    }

    /** Every stored pipeline, newest change first: the steps are counted here, not sent. */
    public List<Map<String, Object>> list() {
        ensureIndex();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 100);
        body.put("query", Map.of("match_all", Map.of()));
        body.put("sort", List.of(Map.of("updated", Map.of("order", "desc", "unmapped_type", "date"))));
        JsonNode json = es.require(es.raw("POST", "/" + PIPELINE_INDEX + "/_search", body), "List pipelines");
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode hit : json.path("hits").path("hits")) {
            JsonNode source = hit.path("_source");
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("id", source.path("id").asText(hit.path("_id").asText("")));
            summary.put("name", source.path("name").asText(""));
            summary.put("description", source.path("description").asText(""));
            summary.put("tags", values(source.path("tags")));
            summary.put("steps", source.path("steps").size());
            summary.put("updated", source.path("updated").asText(""));
            // the timer's own state, so a list of pipelines says which of them run on a schedule
            if (source.has("schedule") && source.path("schedule").isObject()) {
                summary.put("schedule", source.path("schedule"));
            }
            out.add(summary);
        }
        return out;
    }

    /** One pipeline exactly as it was stored, every step included: the document is the display. */
    public Map<String, Object> get(String id) {
        ensureIndex();
        EsClient.EsResponse response = es.raw("GET", "/" + PIPELINE_INDEX + "/_doc/" + EsClient.enc(id), null);
        if (response.status() == 404) {
            throw new ApiException(404, "No pipeline \"" + id + "\" - GET /api/pipeline lists the stored ones");
        }
        return map(es.require(response, "Read pipeline").path("_source"));
    }

    /**
     * Stores a new pipeline. The id comes from the body when it has one and from the name
     * otherwise, slugged either way; a definition that would not run is refused here rather than
     * failing halfway through a run.
     */
    public Map<String, Object> create(Map<String, Object> body) {
        ensureIndex();
        Map<String, Object> doc = new LinkedHashMap<>(body == null ? Map.of() : body);
        Object named = doc.get("id") == null ? doc.get("name") : doc.get("id");
        String id = slug(named);
        if (id.isBlank()) {
            throw new ApiException(400, "A pipeline needs a name or an id");
        }
        if (String.valueOf(doc.getOrDefault("name", "")).isBlank()) {
            doc.put("name", id);
        }
        doc.put("id", id);
        validate(doc);
        if (es.raw("HEAD", "/" + PIPELINE_INDEX + "/_doc/" + EsClient.enc(id), null).status() == 200) {
            throw new ApiException(409, "Pipeline \"" + id + "\" already exists - PUT /api/pipeline/"
                    + id + " to update it");
        }
        String now = Instant.now().toString();
        doc.put("created", now);
        doc.put("updated", now);
        store(id, doc);
        return doc;
    }

    /** Replaces the editable fields of a stored pipeline, then validates the whole definition. */
    public Map<String, Object> update(String id, Map<String, Object> body) {
        Map<String, Object> doc = get(id);
        Map<String, Object> patch = body == null ? Map.of() : body;
        if (patch.containsKey("id") && !slug(patch.get("id")).equals(String.valueOf(doc.get("id")))) {
            throw new ApiException(400, "A pipeline id cannot be changed - delete it and create the new one");
        }
        for (String field : EDITABLE) {
            if (patch.containsKey(field)) {
                doc.put(field, patch.get(field));
            }
        }
        validate(doc);
        doc.put("updated", Instant.now().toString());
        store(id, doc);
        return doc;
    }

    /** Removes a pipeline outright; there is no archive. */
    public Map<String, Object> delete(String id) {
        ensureIndex();
        EsClient.EsResponse response = es.raw("DELETE",
                "/" + PIPELINE_INDEX + "/_doc/" + EsClient.enc(id) + "?refresh=true", null);
        if (response.status() == 404) {
            throw new ApiException(404, "No pipeline \"" + id + "\"");
        }
        if (!response.ok()) {
            throw new ApiException(response.status(),
                    "Could not delete " + id + ": " + EsClient.reason(response.body()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", id);
        return out;
    }

    /**
     * Appends one component to a pipeline. The component is named either by its key from
     * GET /api/pipeline/components or by the endpoint it mirrors, and its parameters are merged
     * over the step template the catalogue carries, so the caller overrides only what it means to.
     */
    public Map<String, Object> addStep(String id, Map<String, Object> body) {
        Map<String, Object> doc = get(id);
        Map<String, Object> request = body == null ? Map.of() : body;
        String component = text(request.get("component"));
        String endpoint = text(request.get("endpoint"));
        Map<String, Object> entry = PipelineComponents.find(component, endpoint);
        if (entry == null) {
            throw new ApiException(400, "Name a component from GET /api/pipeline/components, "
                    + "or one of the endpoints it lists");
        }
        Map<String, Object> params = request.get("params") instanceof Map<?, ?> given
                ? stringKeys(given)
                : new LinkedHashMap<>();
        if (!text(request.get("id")).isBlank()) {
            params.put("id", text(request.get("id")));
        }
        List<Map<String, Object>> steps = steps(doc);
        List<Map<String, Object>> templates = templates(entry);
        List<String> added = new ArrayList<>();
        for (Map<String, Object> template : templates) {
            Map<String, Object> step = new LinkedHashMap<>(template);
            step.putAll(params);
            if (text(step.get("id")).isBlank()) {
                step.put("id", nextStepId(steps));
            }
            step.put("from", entry.get("key"));
            steps.add(step);
            added.add(String.valueOf(step.get("id")));
        }
        doc.put("steps", steps);
        validate(doc);
        doc.put("updated", Instant.now().toString());
        store(id, doc);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pipeline", doc);
        out.put("added", added);
        return out;
    }

    /** Removes one step by its id, then validates what is left. */
    public Map<String, Object> removeStep(String id, String stepId) {
        Map<String, Object> doc = get(id);
        List<Map<String, Object>> steps = steps(doc);
        boolean removed = steps.removeIf(step -> stepId.equals(text(step.get("id"))));
        if (!removed) {
            throw new ApiException(404, "No step \"" + stepId + "\" in pipeline \"" + id + "\"");
        }
        doc.put("steps", steps);
        validate(doc);
        doc.put("updated", Instant.now().toString());
        store(id, doc);
        return doc;
    }

    /**
     * Writes the thirty-one sample pipelines into the index. A pipeline that is already stored is left
     * alone unless replace is on, so seeding twice never overwrites a definition that was edited.
     * The two benchmark samples carry their hourly schedule in the document itself, so a fresh
     * install starts with both of them running once an hour.
     */
    public Map<String, Object> seed(boolean replace) {
        ensureIndex();
        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> sample : PipelineSamples.all()) {
            String id = text(sample.get("id"));
            ids.add(id);
            boolean exists = es.raw("HEAD", "/" + PIPELINE_INDEX + "/_doc/" + EsClient.enc(id), null).status() == 200;
            if (exists && !replace) {
                skipped++;
                continue;
            }
            String now = Instant.now().toString();
            Map<String, Object> doc = new LinkedHashMap<>(sample);
            doc.put("created", exists ? get(id).get("created") : now);
            doc.put("updated", now);
            store(id, doc);
            if (exists) {
                updated++;
            } else {
                created++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("index", PIPELINE_INDEX);
        out.put("created", created);
        out.put("updated", updated);
        out.put("skipped", skipped);
        out.put("pipelines", ids);
        return out;
    }

    /**
     * Every start makes sure the samples are stored: seed(false) writes only the ones that are
     * missing, so a pipeline that was edited is never overwritten and the samples are available
     * even when the index already holds pipelines of your own. A cluster that is down never
     * fails the boot.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void seedOnStartup() {
        try {
            Map<String, Object> result = seed(false);
            log.info("Sample pipelines: {} created, {} already stored in {}", result.get("created"),
                    result.get("skipped"), PIPELINE_INDEX);
        } catch (RuntimeException error) {
            log.warn("Pipeline seed skipped: {}", error.getMessage());
        }
    }

    /**
     * A definition is refused unless every step can actually run: a known type, a real search
     * mode, a prompt on an llm step, and a search before any step that reads its hits.
     */
    private void validate(Map<String, Object> doc) {
        List<Map<String, Object>> steps = steps(doc);
        if (steps.isEmpty()) {
            throw new ApiException(400, "A pipeline needs at least one step");
        }
        boolean searched = false;
        for (Map<String, Object> step : steps) {
            String type = text(step.get("type"));
            if (!STEP_TYPES.contains(type)) {
                throw new ApiException(400, "Unknown step type \"" + type + "\" - the runner knows " + STEP_TYPES);
            }
            if ("search".equals(type)) {
                String mode = text(step.get("mode")).isBlank() ? "text" : text(step.get("mode")).toLowerCase(Locale.ROOT);
                if (!MODES.contains(mode)) {
                    throw new ApiException(400, "A search step takes mode text, knn or hybrid - not \""
                            + step.get("mode") + "\"");
                }
                searched = true;
            }
            if ("rag".equals(type) && !searched) {
                throw new ApiException(400, "A rag step reads the hits of the search before it - "
                        + "add a search step ahead of it");
            }
            if ("rerank".equals(type) && !searched) {
                throw new ApiException(400, "A rerank step reorders the hits of the search before it - "
                        + "add a search step ahead of it");
            }
            if ("llm".equals(type) && text(step.get("prompt")).isBlank()) {
                throw new ApiException(400, "An llm step needs a prompt");
            }
            if ("ingest".equals(type) && text(step.get("coreName")).isBlank()) {
                throw new ApiException(400, "An ingest step needs the core it builds: coreName");
            }
            if ("fileImport".equals(type) && text(step.get("directory")).isBlank()) {
                throw new ApiException(400, "A fileImport step needs the directory it imports: directory");
            }
        }
    }

    /** Writes one document under its id and asks for a refresh, so the next list already shows it. */
    private void store(String id, Map<String, Object> doc) {
        EsClient.EsResponse response = es.raw("PUT",
                "/" + PIPELINE_INDEX + "/_doc/" + EsClient.enc(id) + "?refresh=true", doc);
        if (!response.ok()) {
            throw new ApiException(response.status(),
                    "Could not store pipeline " + id + ": " + EsClient.reason(response.body()));
        }
    }

    /** The step list of a document, refused when it is not an array of objects. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> steps(Map<String, Object> doc) {
        Object value = doc.get("steps");
        if (value == null) {
            return new ArrayList<>();
        }
        if (!(value instanceof List<?> list)) {
            throw new ApiException(400, "steps has to be an array of step objects");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new ApiException(400, "Every step has to be an object");
            }
            out.add(stringKeys(map));
        }
        return out;
    }

    /** The step templates one catalogue entry carries. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> templates(Map<String, Object> entry) {
        Object value = entry.get("steps");
        return value instanceof List<?> ? (List<Map<String, Object>>) value : new ArrayList<>();
    }

    /** The next free step id, so two additions never share one. */
    private static String nextStepId(List<Map<String, Object>> steps) {
        int n = steps.size() + 1;
        while (true) {
            String candidate = "s" + n;
            boolean taken = false;
            for (Map<String, Object> step : steps) {
                if (candidate.equals(text(step.get("id")))) {
                    taken = true;
                    break;
                }
            }
            if (!taken) {
                return candidate;
            }
            n++;
        }
    }

    /** A name or id as a document id: lowercase, words joined by one dash. */
    public static String slug(Object value) {
        if (value == null) {
            return "";
        }
        return String.valueOf(value).toLowerCase(Locale.ROOT).trim()
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
    }

    /** A field read as text, with null and a missing field both empty. */
    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** A map whose keys are already strings is returned as it is, so its values stay mutable. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> stringKeys(Map<?, ?> map) {
        boolean plain = true;
        for (Object key : map.keySet()) {
            if (!(key instanceof String)) {
                plain = false;
                break;
            }
        }
        if (plain) {
            return (Map<String, Object>) map;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            out.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return out;
    }

    /** One stored document as a mutable map, which is what an update patches. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> map(JsonNode node) {
        return mapper.convertValue(node, Map.class);
    }

    /** A JSON array as a list, and anything else as an empty one. */
    @SuppressWarnings("unchecked")
    private List<Object> values(JsonNode node) {
        return node != null && node.isArray() ? mapper.convertValue(node, List.class) : List.of();
    }
}
