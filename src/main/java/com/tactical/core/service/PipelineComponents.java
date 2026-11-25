package com.tactical.core.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The components a pipeline is built from. Every entry is a step the runner executes, paired with
 * the endpoint it mirrors, so a client can list them, let the caller pick one, and post the pick
 * back to /api/pipeline/{id}/steps as {"component": key} or {"endpoint": "POST /api/search"}.
 */
public final class PipelineComponents {

    /** Holder only: never instantiated. */
    private PipelineComponents() {
    }

    /** Every component, in the order a builder should offer them. */
    public static List<Map<String, Object>> all() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(component("search.text", "BM25 search", "Full text search over title and snippet",
                "POST", "/api/search", List.of("k", "cores"),
                steps(step("search", Map.of("mode", "text", "k", 10)))));
        out.add(component("search.knn", "Semantic search", "Dense vector kNN over the stored vectors",
                "POST", "/api/search", List.of("k", "cores"),
                steps(step("search", Map.of("mode", "knn", "k", 10)))));
        out.add(component("search.hybrid", "Hybrid search", "Both lists, fused with reciprocal rank fusion",
                "POST", "/api/search", List.of("k", "cores"),
                steps(step("search", Map.of("mode", "hybrid", "k", 10)))));
        out.add(component("search.tags", "Tag scoped search", "kNN restricted to the documents carrying a tag path",
                "POST", "/api/search", List.of("k", "cores", "tags"),
                steps(step("search", Map.of("mode", "knn", "k", 5, "tags", List.of("{{query}}"))))));
        out.add(component("tags.counts", "Tag counts", "The tags in scope with how many documents carry each",
                "POST", "/api/search/tags", List.of("cores"),
                steps(step("tagCounts", Map.of()))));
        out.add(component("rag.synthesize", "Cited answer", "An answer over the originals behind the hits before it",
                "POST", "/api/rag/synthesize", List.of("limit", "persona", "model"),
                steps(step("rag", Map.of("limit", 8)))));
        out.add(component("rag.chat", "Search and answer", "A hybrid search and its cited answer in one step pair",
                "POST", "/api/rag/chat", List.of("k", "cores", "persona", "model"),
                steps(step("search", Map.of("mode", "hybrid", "k", 5)), step("rag", Map.of("limit", 5)))));
        out.add(component("llm.brief", "Written brief", "One completion over the hits, in prose",
                "POST", "/api/chat", List.of("prompt", "model", "persona"),
                steps(step("llm", Map.of("prompt",
                        "Write a five sentence brief on \"{{query}}\" from the hits below. "
                                + "Name the documents you used.\n\nHITS:\n{{hits}}")))));
        out.add(component("llm.keywords", "Next keywords", "One completion asking for JSON: the terms a reader should try next",
                "POST", "/api/search/keywords", List.of("prompt", "model", "json"),
                steps(step("llm", Map.of("json", true, "prompt",
                        "Read the hits below and answer with a JSON object of one key, keywords: "
                                + "an array of five objects, each with a term and a why.\n"
                                + "QUESTION: {{query}}\nHITS:\n{{hits}}")))));
        return out;
    }

    /** The component a key or an endpoint names, or null when the catalogue carries neither. */
    public static Map<String, Object> find(String component, String endpoint) {
        String wanted = endpoint == null ? "" : endpoint.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
        for (Map<String, Object> entry : all()) {
            String key = String.valueOf(entry.get("key"));
            String mirror = String.valueOf(entry.get("endpoint")).toUpperCase(Locale.ROOT);
            if (component != null && !component.isBlank() && component.trim().equalsIgnoreCase(key)) {
                return entry;
            }
            if (!wanted.isBlank() && wanted.equals(mirror)) {
                return entry;
            }
        }
        return null;
    }

    /** One catalogue entry: its key, what it does, the endpoint it mirrors and the steps it adds. */
    private static Map<String, Object> component(String key, String name, String summary, String method,
                                                 String path, List<String> params,
                                                 List<Map<String, Object>> steps) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("key", key);
        entry.put("name", name);
        entry.put("summary", summary);
        entry.put("method", method);
        entry.put("path", path);
        entry.put("endpoint", method + " " + path);
        entry.put("params", params);
        entry.put("steps", steps);
        return entry;
    }

    /** One step template, the fields the component needs already set. */
    private static Map<String, Object> step(String type, Map<String, Object> fields) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("type", type);
        step.putAll(fields);
        return step;
    }

    /** The templates of one entry, in the order they are appended. */
    @SafeVarargs
    private static List<Map<String, Object>> steps(Map<String, Object>... items) {
        return new ArrayList<>(List.of(items));
    }
}
