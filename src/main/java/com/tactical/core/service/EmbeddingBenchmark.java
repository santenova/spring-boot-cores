package com.tactical.core.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Compares the embedding models of the LLM endpoint index. One probe text is embedded on every
 * endpoint, with the model that endpoint names or with every model the caller lists, and each
 * call is timed, so the fastest host and model are known before an ingest depends on them. A
 * model that cannot answer is reported with the host's own reason instead of failing the run.
 */
@Service
public class EmbeddingBenchmark {

    /** The probe a run embeds when the caller sends none. */
    public static final String DEFAULT_PROBE = "Microplastics in marine food webs and marine "
            + "conservation: one probe sentence, embedded to time the model that answers.";

    private final OllamaClient ollama;
    private final LlmEndpoints endpoints;

    /** Wires the model client and the endpoint index the benchmark walks. */
    public EmbeddingBenchmark(OllamaClient ollama, LlmEndpoints endpoints) {
        this.ollama = ollama;
        this.endpoints = endpoints;
    }

    /**
     * Times every embedding model in the index: runs repeats per model and the best one is kept,
     * so a cold first call does not decide the ranking. activate=true makes the endpoint of the
     * fastest model the one every later call goes to.
     */
    public Map<String, Object> run(String text, Integer runs, List<String> models, boolean activate) {
        String probe = text == null || text.isBlank() ? DEFAULT_PROBE : text.trim();
        int repeats = runs == null || runs < 1 ? 2 : Math.min(runs, 5);
        long started = System.currentTimeMillis();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (LlmEndpoints.LlmEndpoint endpoint : endpoints.all()) {
            List<String> wanted = models == null || models.isEmpty()
                    ? candidates(endpoint)
                    : models;
            for (String model : wanted) {
                if (model == null || model.isBlank()) {
                    continue;
                }
                rows.add(measure(endpoint, model.trim(), probe, repeats));
            }
        }
        // the ones that answered, fastest first; a model that failed is listed after them
        rows.sort((a, b) -> {
            boolean aOk = Boolean.TRUE.equals(a.get("ok"));
            boolean bOk = Boolean.TRUE.equals(b.get("ok"));
            if (aOk != bOk) {
                return aOk ? -1 : 1;
            }
            return Long.compare(number(a.get("ms")), number(b.get("ms")));
        });
        Map<String, Object> fastest = null;
        int rank = 0;
        for (Map<String, Object> row : rows) {
            if (Boolean.TRUE.equals(row.get("ok"))) {
                rank++;
                row.put("rank", rank);
                if (fastest == null) {
                    fastest = row;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", probe);
        out.put("runs", repeats);
        out.put("endpoints", endpoints.all().size());
        out.put("models", rows);
        out.put("table", table(rows));
        out.put("fastest", fastest);
        out.put("activated", null);
        if (activate && fastest != null) {
            String id = String.valueOf(fastest.get("endpoint"));
            endpoints.activate(id);
            out.put("activated", id);
        }
        out.put("tookMs", System.currentTimeMillis() - started);
        return out;
    }

    /**
     * The models a run times when the caller names none: every model the host serves whose id
     * carries "embed", plus the endpoint's own embedding model. A host that lists its models is
     * therefore compared across all of them, and one that cannot be listed still contributes the
     * model it names.
     */
    private List<String> candidates(LlmEndpoints.LlmEndpoint endpoint) {
        List<String> wanted = new ArrayList<>();
        try {
            for (String id : ollama.listModels(endpoint)) {
                if (id.toLowerCase().contains("embed")) {
                    wanted.add(id);
                }
            }
        } catch (RuntimeException ignored) {
            // a host that cannot list its models is timed on the one it names
        }
        String own = endpoint.embeddingModel();
        if (own != null && !own.isBlank() && !wanted.contains(own.trim())) {
            wanted.add(own.trim());
        }
        return wanted;
    }

    /** Every timed model as one plain-text table, so a report can quote the run as it is. */
    private static String table(List<Map<String, Object>> rows) {
        StringBuilder text = new StringBuilder();
        text.append(String.format("%-4s %-18s %-26s %-6s %8s  %s%n",
                "rank", "endpoint", "model", "dims", "ms", "status"));
        for (Map<String, Object> row : rows) {
            text.append(String.format("%-4s %-18s %-26s %-6s %8s  %s%n",
                    row.get("rank") == null ? "-" : String.valueOf(row.get("rank")),
                    row.get("endpoint"),
                    row.get("model"),
                    row.get("dims"),
                    row.get("ms"),
                    Boolean.TRUE.equals(row.get("ok"))
                            ? "ok" : "failed: " + row.get("error")));
        }
        return text.toString().stripTrailing();
    }

    /** One model on one endpoint, embedded runs times; the fastest of them is reported. */
    private Map<String, Object> measure(LlmEndpoints.LlmEndpoint endpoint, String model, String probe,
                                        int repeats) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("endpoint", endpoint.id());
        row.put("label", endpoint.label());
        row.put("model", model);
        row.put("baseUrl", endpoint.baseUrl());
        List<Long> times = new ArrayList<>();
        int dims = 0;
        boolean ok = true;
        String error = "";
        for (int i = 0; i < repeats; i++) {
            long start = System.nanoTime();
            try {
                double[] vector = ollama.embed(probe, endpoint, model);
                times.add((System.nanoTime() - start) / 1_000_000L);
                dims = vector.length;
            } catch (RuntimeException failure) {
                ok = false;
                error = String.valueOf(failure.getMessage());
                break;
            }
        }
        long best = times.isEmpty() ? 0L : times.stream().mapToLong(Long::longValue).min().orElse(0L);
        row.put("ok", ok);
        row.put("dims", dims);
        row.put("ms", best);
        row.put("runs", times);
        if (!ok) {
            row.put("error", error);
        }
        return row;
    }

    /** A value read as a long, with a missing one read as zero. */
    private static long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }
}
