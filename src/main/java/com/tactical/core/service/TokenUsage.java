package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * One record per model call, holding the operation, the endpoint, the model, the user prompt it
 * was made with, the input and output tokens and how long the call took. Every model call of the API goes through OllamaClient, so
 * this is the one place the whole service's usage is written, and /api/llm/usage reads the totals
 * back as an aggregation over all of them.
 */
@Service
public class TokenUsage {

    /** One document per model call, beside the cores it fed. */
    public static final String INDEX = "knowledge_llm_usage";

    private static final Logger log = LoggerFactory.getLogger(TokenUsage.class);

    private final EsClient es;
    private final ObjectMapper mapper;
    private final TelemetryFeed feed;
    private final ApiKeyService keys;

    /** Wires the cluster, the mapper, the telemetry feed and the key the request arrived with. */
    public TokenUsage(EsClient es, ObjectMapper mapper, TelemetryFeed feed, ApiKeyService keys) {
        this.es = es;
        this.mapper = mapper;
        this.feed = feed;
        this.keys = keys;
    }

    /**
     * Records one call. The prompt is the user's own words the call was made with, clipped so one
     * long document cannot fill the index. A count the host did not report is written as zero, and
     * a failure to write is logged rather than thrown: the call it describes has already answered.
     */
    public void record(String operation, String endpoint, String model, String prompt,
                       int promptTokens, int completionTokens, long ms) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", "use_" + UUID.randomUUID().toString().substring(0, 8));
        entry.put("operation", operation);
        entry.put("endpoint", endpoint);
        entry.put("model", model);
        entry.put("prompt", clip(prompt));
        entry.put("prompt_tokens", Math.max(promptTokens, 0));
        entry.put("completion_tokens", Math.max(completionTokens, 0));
        entry.put("total_tokens", Math.max(promptTokens, 0) + Math.max(completionTokens, 0));
        entry.put("ms", ms);
        // the API key the call was made with, so the log reads per client as well as per model
        entry.put("key", keys.currentId());
        entry.put("at", Instant.now().toString());
        keys.charge(String.valueOf(entry.get("key")),
                Math.max(promptTokens, 0) + Math.max(completionTokens, 0));
        // the OpenAI style timestamp of the record, and the field a subscriber sees first
        entry.put("created", Instant.now().getEpochSecond());
        try {
            EsClient.EsResponse response = es.raw("PUT",
                    "/" + INDEX + "/_doc/" + entry.get("id"), entry);
            if (!response.ok()) {
                log.warn("Usage log write failed (HTTP {})", response.status());
                return;
            }
            // only a record that was stored is broadcast, so the feed never outruns the log
            feed.publish(event(entry));
        } catch (RuntimeException error) {
            log.warn("Usage log write failed: {}", error.getMessage());
        }
    }

    /**
     * One record as a subscriber reads it: the id, the operation, the LLM connection it went to,
     * the model, the prompt, the OpenAI usage object and how long it took.
     */
    private static Map<String, Object> event(Map<String, Object> entry) {
        Map<String, Object> tokens = new LinkedHashMap<>();
        tokens.put("prompt_tokens", entry.get("prompt_tokens"));
        tokens.put("completion_tokens", entry.get("completion_tokens"));
        tokens.put("total_tokens", entry.get("total_tokens"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", entry.get("id"));
        out.put("object", "llm.usage");
        out.put("created", entry.get("created"));
        out.put("operation", entry.get("operation"));
        out.put("connection", entry.get("endpoint"));
        out.put("model", entry.get("model"));
        out.put("prompt", entry.get("prompt"));
        out.put("usage", tokens);
        out.put("key", entry.get("key"));
        out.put("ms", entry.get("ms"));
        return out;
    }

    /**
     * The newest records of one operation, so a caller can read what the calls of a moment ago
     * actually took: the endpoint, the model, the milliseconds and when it ran. An empty list when
     * the index holds none or cannot be read, because a caller like the speed test still has its
     * own probe to rank the hosts on.
     */
    public List<Map<String, Object>> recent(String operation, int size) {
        int limit = Math.max(1, Math.min(size, 500));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", limit);
        body.put("sort", List.of(Map.of("at", Map.of("order", "desc"))));
        if (operation != null && !operation.isBlank()) {
            body.put("query", Map.of("match", Map.of("operation", operation)));
        }
        body.put("_source", List.of("endpoint", "model", "ms", "at"));
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            es.raw("POST", "/" + INDEX + "/_refresh", null);
            EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", body);
            if (response.status() == 404) {
                return out;
            }
            JsonNode json = es.require(response, "Usage log");
            for (JsonNode hit : json.path("hits").path("hits")) {
                JsonNode source = hit.path("_source");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("endpoint", source.path("endpoint").asText(""));
                row.put("model", source.path("model").asText(""));
                row.put("ms", source.path("ms").asLong(0));
                row.put("at", source.path("at").asText(""));
                out.add(row);
            }
        } catch (RuntimeException error) {
            log.warn("Usage read failed: {}", error.getMessage());
        }
        return out;
    }

    /**
     * The totals over every call, the per-model breakdown and the newest calls. The index is
     * refreshed first, so a call made a moment ago is already counted.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> summary(int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        Map<String, Object> sums = new LinkedHashMap<>();
        sums.put("prompt_tokens", Map.of("sum", Map.of("field", "prompt_tokens")));
        sums.put("completion_tokens", Map.of("sum", Map.of("field", "completion_tokens")));
        sums.put("total_tokens", Map.of("sum", Map.of("field", "total_tokens")));
        Map<String, Object> totals = new LinkedHashMap<>(sums);
        totals.put("calls", Map.of("value_count", Map.of("field", "at")));
        Map<String, Object> byModel = new LinkedHashMap<>();
        byModel.put("terms", Map.of("field", "model.keyword", "size", 50));
        byModel.put("aggs", sums);
        // a bare name is not an aggregation, so the sums sit inside a match-all filter bucket: the
        // answer is aggregations.totals.<sum>, and the bucket covers every call in the index
        Map<String, Object> byKey = new LinkedHashMap<>();
        byKey.put("terms", Map.of("field", "key.keyword", "size", 50));
        byKey.put("aggs", sums);
        // the drilldown: what chats, network turns, embeddings and pings each cost, so the usage
        // panel can be read per kind of call instead of one lump sum
        Map<String, Object> byOperation = new LinkedHashMap<>();
        byOperation.put("terms", Map.of("field", "operation.keyword", "size", 20));
        byOperation.put("aggs", sums);
        Map<String, Object> aggs = new LinkedHashMap<>();
        aggs.put("totals", Map.of("filter", Map.of("match_all", Map.of()), "aggs", totals));
        aggs.put("by_model", byModel);
        aggs.put("by_key", byKey);
        aggs.put("by_operation", byOperation);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", size);
        body.put("sort", List.of(Map.of("at", Map.of("order", "desc"))));
        body.put("aggs", aggs);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("index", INDEX);
        es.raw("POST", "/" + INDEX + "/_refresh", null);
        EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", body);
        if (response.status() == 404) {
            out.put("calls", 0);
            out.put("prompt_tokens", 0);
            out.put("completion_tokens", 0);
            out.put("total_tokens", 0);
            out.put("models", List.of());
            out.put("keys", List.of());
            out.put("operations", List.of());
            out.put("recent", List.of());
            return out;
        }
        JsonNode json = es.require(response, "Usage log");
        JsonNode total = json.path("aggregations").path("totals");
        out.put("calls", total.path("calls").path("value").asLong(0));
        out.put("prompt_tokens", number(total.path("prompt_tokens").path("value")));
        out.put("completion_tokens", number(total.path("completion_tokens").path("value")));
        out.put("total_tokens", number(total.path("total_tokens").path("value")));
        List<Map<String, Object>> models = new ArrayList<>();
        for (JsonNode bucket : json.path("aggregations").path("by_model").path("buckets")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("model", bucket.path("key").asText(""));
            row.put("calls", bucket.path("doc_count").asLong(0));
            row.put("prompt_tokens", number(bucket.path("prompt_tokens").path("value")));
            row.put("completion_tokens", number(bucket.path("completion_tokens").path("value")));
            row.put("total_tokens", number(bucket.path("total_tokens").path("value")));
            models.add(row);
        }
        out.put("models", models);
        List<Map<String, Object>> keyRows = new ArrayList<>();
        for (JsonNode bucket : json.path("aggregations").path("by_key").path("buckets")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", bucket.path("key").asText(""));
            row.put("calls", bucket.path("doc_count").asLong(0));
            row.put("prompt_tokens", number(bucket.path("prompt_tokens").path("value")));
            row.put("completion_tokens", number(bucket.path("completion_tokens").path("value")));
            row.put("total_tokens", number(bucket.path("total_tokens").path("value")));
            keyRows.add(row);
        }
        out.put("keys", keyRows);
        List<Map<String, Object>> operations = new ArrayList<>();
        for (JsonNode bucket : json.path("aggregations").path("by_operation").path("buckets")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("operation", bucket.path("key").asText(""));
            row.put("calls", bucket.path("doc_count").asLong(0));
            row.put("prompt_tokens", number(bucket.path("prompt_tokens").path("value")));
            row.put("completion_tokens", number(bucket.path("completion_tokens").path("value")));
            row.put("total_tokens", number(bucket.path("total_tokens").path("value")));
            operations.add(row);
        }
        out.put("operations", operations);
        List<Map<String, Object>> recent = new ArrayList<>();
        for (JsonNode hit : json.path("hits").path("hits")) {
            recent.add(mapper.convertValue(hit.path("_source"), Map.class));
        }
        out.put("recent", recent);
        return out;
    }

    /** A count read as a long, with a missing or non-numeric value as zero. */
    private static long number(JsonNode value) {
        return value.isNumber() ? value.asLong() : 0L;
    }

    /** The prompt as it is stored: at most 500 characters, so the log stays a log. */
    private static String clip(String prompt) {
        if (prompt == null) {
            return "";
        }
        String trimmed = prompt.trim();
        return trimmed.length() <= 500 ? trimmed : trimmed.substring(0, 500);
    }
}
