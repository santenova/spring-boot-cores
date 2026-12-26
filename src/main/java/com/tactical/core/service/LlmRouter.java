package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Routes a prompt to the fastest working endpoint. The ranking is the speed test's own - the Ollama
 * endpoints of the index, scored on their ping and on the calls they actually answered, fastest
 * first - and it is kept for a few minutes, so a burst of prompts pays for one test rather than one
 * per call. A host that fails while answering is passed
 * over and the next fastest is tried, so the answer arrives even when the fastest host has just
 * gone down, and a host that failed is dropped from the ranking until it is tested again.
 */
@Service
public class LlmRouter {

    /** How long a ranking is reused before the hosts are pinged again. */
    public static final long CACHE_MS = 5 * 60 * 1000L;

    private final OllamaClient ollama;
    private final LlmSpeedTest speeds;
    private final LlmEndpoints endpoints;

    private List<String> ranked = new ArrayList<>();
    private long rankedAt = 0L;

    /** Wires the model client, the speed test that ranks the hosts, and the index they come from. */
    public LlmRouter(OllamaClient ollama, LlmSpeedTest speeds, LlmEndpoints endpoints) {
        this.ollama = ollama;
        this.speeds = speeds;
        this.endpoints = endpoints;
    }

    /**
     * Answers one prompt from the fastest working endpoint: the ranking is refreshed when it is
     * stale or when the caller asks for it, the hosts are tried in that order, and the first one
     * that answers wins. The answer names the host, its URL, the model and the time the call took,
     * with the ones that failed before it.
     */
    public Map<String, Object> route(String prompt, String model, Boolean refresh, Integer runs) {
        if (prompt == null || prompt.isBlank()) {
            throw new ApiException(400, "A prompt is required to route");
        }
        String asked = prompt.trim();
        long started = System.currentTimeMillis();
        List<String> order = order(Boolean.TRUE.equals(refresh), runs);
        List<Map<String, Object>> tried = new ArrayList<>();
        List<Map<String, String>> messages = List.of(Map.of("role", "user", "content", asked));
        for (String id : order) {
            LlmEndpoints.LlmEndpoint endpoint = find(id);
            if (endpoint == null) {
                continue;
            }
            // a run that names a model asks every host for it, so a host that does not serve it
            // fails over to the next one instead of answering with something else
            String chosen = model == null || model.isBlank() ? endpoint.chatModel() : model.trim();
            long callStart = System.nanoTime();
            try {
                String answer = ollama.chat(messages, endpoint, chosen);
                long ms = (System.nanoTime() - callStart) / 1_000_000L;
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("prompt", asked);
                out.put("endpoint", endpoint.id());
                out.put("label", endpoint.label());
                out.put("baseUrl", endpoint.baseUrl());
                out.put("model", chosen);
                out.put("answer", answer);
                out.put("ms", ms);
                out.put("tried", tried);
                out.put("ranking", order);
                out.put("routed", true);
                out.put("tookMs", System.currentTimeMillis() - started);
                return out;
            } catch (RuntimeException failure) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("endpoint", id);
                row.put("ms", (System.nanoTime() - callStart) / 1_000_000L);
                row.put("error", String.valueOf(failure.getMessage()));
                tried.add(row);
                // a host that just failed is left out of the ranking, so the next call skips it
                forget(id);
            }
        }
        throw new ApiException(502, "No endpoint answered the prompt. Tried: " + tried);
    }

    /** The ranking a route uses: the cached one, or a fresh speed test when it is stale. */
    private synchronized List<String> order(boolean refresh, Integer runs) {
        long now = System.currentTimeMillis();
        if (refresh || ranked.isEmpty() || now - rankedAt > CACHE_MS) {
            Map<String, Object> test = speeds.run(null, runs == null ? 1 : runs, null);
            List<String> ids = new ArrayList<>();
            if (test.get("pings") instanceof List<?> pings) {
                for (Object item : pings) {
                    if (item instanceof Map<?, ?> row && Boolean.TRUE.equals(row.get("ok"))) {
                        ids.add(String.valueOf(row.get("endpoint")));
                    }
                }
            }
            ranked = ids;
            rankedAt = now;
        }
        return new ArrayList<>(ranked);
    }

    /** Drops one host from the ranking until the next test, so a failed host is not retried first. */
    private synchronized void forget(String id) {
        List<String> kept = new ArrayList<>(ranked);
        kept.remove(id);
        ranked = kept;
    }

    /** One endpoint of the index by id, or null when it was removed while the run was going. */
    private LlmEndpoints.LlmEndpoint find(String id) {
        for (LlmEndpoints.LlmEndpoint endpoint : endpoints.all()) {
            if (endpoint.id().equals(id)) {
                return endpoint;
            }
        }
        return null;
    }
}
