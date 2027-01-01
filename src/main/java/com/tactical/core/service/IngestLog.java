package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.Dtos.IngestRequest;
import com.tactical.core.api.Dtos.IngestResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * One record per successful ingest: which endpoint was called, the parameters it was given and
 * what it created. The log lives in its own index, so the question "what was ingested, when and
 * with which options" is answered in one place for every shape of ingest - a core built from
 * topics, a posted file, a file fetched from a url and a background job.
 */
@Service
public class IngestLog {

    /** One document per successful ingest, beside the cores it created. */
    public static final String INDEX = "knowledge_ingest_log";

    private static final Logger log = LoggerFactory.getLogger(IngestLog.class);

    private final EsClient es;
    private final ObjectMapper mapper;

    /** Wires the cluster client and the JSON mapper the entries are read back with. */
    public IngestLog(EsClient es, ObjectMapper mapper) {
        this.es = es;
        this.mapper = mapper;
    }

    /**
     * Writes one entry. It is indexed with refresh=true, so a caller can read back what it just
     * ingested, and a failure is logged rather than thrown: the ingest itself already succeeded.
     */
    public void success(String endpoint, Map<String, Object> request, Map<String, Object> created) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", "ing_" + UUID.randomUUID().toString().substring(0, 8));
        entry.put("endpoint", endpoint);
        entry.put("status", "success");
        entry.put("at", Instant.now().toString());
        entry.put("request", request);
        entry.put("created", created);
        try {
            EsClient.EsResponse response = es.raw("PUT",
                    "/" + INDEX + "/_doc/" + entry.get("id") + "?refresh=true", entry);
            if (!response.ok()) {
                log.warn("Ingest log write failed (HTTP {})", response.status());
            }
        } catch (RuntimeException error) {
            log.warn("Ingest log write failed: {}", error.getMessage());
        }
    }

    /**
     * Logs one file or url import: the shaping options plus the name it came from. A dry run
     * creates nothing, so it is not an ingest and leaves no entry.
     */
    public void imported(String endpoint, String nameKey, String name, FileIngestOptions options,
                         Map<String, Object> result) {
        if (options.dryRun()) {
            return;
        }
        Map<String, Object> request = parameters(options);
        if (name != null && !name.isBlank()) {
            request.put(nameKey, name);
        }
        success(endpoint, request, created(result));
    }

    /** The log, newest first: every successful ingest with its parameters and its counts. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> recent(int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("size", size);
        query.put("sort", List.of(Map.of("at", Map.of("order", "desc"))));
        EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", query);
        if (response.status() == 404) {
            return List.of();
        }
        JsonNode json = es.require(response, "Ingest log");
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode hit : json.path("hits").path("hits")) {
            out.add(mapper.convertValue(hit.path("_source"), Map.class));
        }
        return out;
    }

    /** The parameters a core ingest was given, as the log stores them. */
    public static Map<String, Object> parameters(IngestRequest request) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("queries", request.queries());
        parameters.put("coreName", request.coreName());
        parameters.put("expandQueries", request.expandQueries());
        parameters.put("embed", request.embed());
        parameters.put("resultLimit", request.resultLimit());
        parameters.put("skipSingleTag", request.skipSingleTag());
        parameters.put("relevanceCheck", request.relevanceCheck());
        parameters.put("relevanceThreshold", request.relevanceThreshold());
        parameters.put("sourceIndices", request.sourceIndices());
        return parameters;
    }

    /** What a core ingest created: the index, the counts it reached, its vectors and what it filtered. */
    public static Map<String, Object> created(IngestResult result) {
        Map<String, Object> created = new LinkedHashMap<>();
        created.put("index", result.index());
        created.put("indexed", result.indexed());
        created.put("failed", result.failed());
        created.put("vectors", result.vectors());
        created.put("filtered", result.filtered());
        return created;
    }

    /** The shaping parameters a file or url ingest was given, as the log stores them. */
    public static Map<String, Object> parameters(FileIngestOptions options) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("index", options.index());
        parameters.put("mode", options.mode());
        parameters.put("array", options.array());
        parameters.put("include", options.include());
        parameters.put("exclude", options.exclude());
        parameters.put("flatten", options.flatten());
        parameters.put("idField", options.idField());
        parameters.put("idMode", options.idMode());
        parameters.put("mapping", options.mapping());
        parameters.put("recreate", options.recreate());
        parameters.put("append", options.append());
        parameters.put("dryRun", options.dryRun());
        parameters.put("vector", options.vector());
        parameters.put("source", options.source());
        parameters.put("embed", options.embed());
        parameters.put("densevector", options.vectorField());
        return parameters;
    }

    /** What an import created: the import id, the index or indices, and the counts it reported. */
    public static Map<String, Object> created(Map<String, Object> result) {
        Map<String, Object> created = new LinkedHashMap<>();
        for (String key : List.of("importId", "index", "indices", "documents", "indexed", "failed")) {
            if (result.containsKey(key)) {
                created.put(key, result.get(key));
            }
        }
        return created;
    }
}
