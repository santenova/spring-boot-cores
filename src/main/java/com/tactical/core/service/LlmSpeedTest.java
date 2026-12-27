package com.tactical.core.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Times the chat hosts of the LLM endpoint index with one short ping each, then checks that ping
 * against what the calls of the last few minutes actually took. The default set is the Ollama
 * family the index ships with - ollama, ollama-https, ollama-docker, ollama-host and ollama-ngrok -
 * so a run measures the hosts that are meant to serve this stack without naming them; a caller can
 * name other ids instead. Every host is ranked on its probe alone, because that is the one
 * measurement taken the same way on every host; the chat timings of knowledge_llm_usage are
 * reported beside each row but never move it, since each came from whatever prompt that turn
 * carried, on whatever day. The answer carries the ping times, the recent call times, the model
 * list every host serves and the fastest host, and a host that cannot answer is reported with its
 * own reason instead of failing the run.
 */
@Service
public class LlmSpeedTest {

    /** The ping every endpoint answers when the caller sends none: one word, no tokens wasted. */
    public static final String DEFAULT_PROBE = "Reply with the single word: ready";

    /** The endpoints a run pings when it names none: the Ollama family of the endpoint index. */
    public static final String DEFAULT_FAMILY = "ollama";

    /** How many of the newest chat calls the ranking reads, so the check stays one small query. */
    public static final int TELEMETRY_SAMPLE = 200;

    private final OllamaClient ollama;
    private final LlmEndpoints endpoints;
    private final TokenUsage usage;

    /** Wires the model client, the endpoint index and the usage log the ping is checked against. */
    public LlmSpeedTest(OllamaClient ollama, LlmEndpoints endpoints, TokenUsage usage) {
        this.ollama = ollama;
        this.endpoints = endpoints;
        this.usage = usage;
    }

    /**
     * Pings every endpoint the caller names, or the Ollama endpoints of the index when none is
     * named, runs times each, keeps the fastest of them, and answers with the ping times, the model
     * list every host serves, the fastest host and the time the whole test took.
     */
    public Map<String, Object> run(List<String> ids, Integer runs, String probe) {
        String text = probe == null || probe.isBlank() ? DEFAULT_PROBE : probe.trim();
        int repeats = runs == null || runs < 1 ? 2 : Math.min(runs, 5);
        long started = System.currentTimeMillis();
        List<LlmEndpoints.LlmEndpoint> chosen = choose(ids);
        List<Map<String, Object>> pings = new ArrayList<>();
        List<Map<String, Object>> models = new ArrayList<>();
        for (LlmEndpoints.LlmEndpoint endpoint : chosen) {
            // the model list comes first: a host that does not serve the configured chat model is
            // pinged on one it does, instead of being reported as unreachable
            Map<String, Object> listed = modelList(endpoint);
            models.add(listed);
            pings.add(ping(endpoint, text, repeats, listed));
        }
        // what the recent chat calls took is reported beside each ping; the order is then taken
        // from the probes alone, one comparable measurement per host
        Map<String, List<Long>> recent = recentByEndpoint();
        annotate(pings, recent);
        Map<String, Object> fastest = rank(pings);
        Map<String, Object> telemetry = new LinkedHashMap<>();
        telemetry.put("operation", "chat");
        telemetry.put("sample", TELEMETRY_SAMPLE);
        telemetry.put("endpoints", recent.size());
        telemetry.put("calls", recent.values().stream().mapToInt(List::size).sum());
        telemetry.put("note", "the order is the probe time alone, so every host is compared on the same "
                + "measurement; usageMs and usageCalls are the recent chat timings of the usage log, "
                + "reported beside each row and never used for the order");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("probe", text);
        out.put("runs", repeats);
        out.put("endpoints", chosen.size());
        out.put("pings", pings);
        out.put("models", models);
        out.put("telemetry", telemetry);
        out.put("table", table(pings));
        out.put("fastest", fastest);
        out.put("tookMs", System.currentTimeMillis() - started);
        return out;
    }

    /** One line a run can quote: how many hosts answered, and which of them was fastest. */
    public static String summary(Map<?, ?> result) {
        Object pings = result.get("pings");
        int total = pings instanceof List<?> list ? list.size() : 0;
        Object fastest = result.get("fastest");
        if (!(fastest instanceof Map<?, ?> row)) {
            return total + " endpoints pinged, none answered";
        }
        return total + " endpoints pinged, fastest " + row.get("endpoint") + " at " + row.get("ms")
                + " ms (score " + row.get("score") + ", " + row.get("basis") + ")";
    }

    /**
     * Reports what the calls of the last few minutes took beside each ping, without using them for
     * the order: a chat timing comes from whatever prompt that turn carried, so it is evidence for
     * the owner rather than a comparable measurement. A host with no recent call says so, and the
     * score of every row is its own probe time.
     */
    private void annotate(List<Map<String, Object>> pings, Map<String, List<Long>> recent) {
        for (Map<String, Object> row : pings) {
            String id = String.valueOf(row.get("endpoint"));
            List<Long> samples = recent.getOrDefault(id, List.of());
            row.put("score", number(row.get("ms")));
            row.put("basis", "ping");
            if (samples.isEmpty() || !Boolean.TRUE.equals(row.get("ok"))) {
                row.put("usageMs", null);
                row.put("usageCalls", 0);
                continue;
            }
            long total = 0L;
            for (Long sample : samples) {
                total += sample;
            }
            row.put("usageMs", Math.round((double) total / samples.size()));
            row.put("usageCalls", samples.size());
        }
    }

    /**
     * Orders the pings and writes the rank onto every host that answered: fastest probe first, a
     * failed host last with no rank. The order is the probe alone, so the fastest row, the ranking
     * and the rank field can never disagree, and a stale chat timing can never promote a host.
     */
    static Map<String, Object> rank(List<Map<String, Object>> pings) {
        pings.sort((a, b) -> {
            boolean aOk = Boolean.TRUE.equals(a.get("ok"));
            boolean bOk = Boolean.TRUE.equals(b.get("ok"));
            if (aOk != bOk) {
                return aOk ? -1 : 1;
            }
            if (!aOk) {
                return 0;
            }
            int byMs = Long.compare(number(a.get("ms")), number(b.get("ms")));
            return byMs != 0
                    ? byMs
                    : String.valueOf(a.get("endpoint")).compareTo(String.valueOf(b.get("endpoint")));
        });
        Map<String, Object> fastest = null;
        int rank = 0;
        for (Map<String, Object> row : pings) {
            if (Boolean.TRUE.equals(row.get("ok"))) {
                rank++;
                row.put("rank", rank);
                if (fastest == null) {
                    fastest = row;
                }
            }
        }
        return fastest;
    }

    /** Whether an id belongs to the Ollama family a run pings when it names no ids. */
    static boolean inFamily(String id) {
        return id != null && id.toLowerCase(Locale.ROOT).startsWith(DEFAULT_FAMILY);
    }

    /** The chat calls of the usage log, grouped by the endpoint that answered them. */
    private Map<String, List<Long>> recentByEndpoint() {
        Map<String, List<Long>> out = new LinkedHashMap<>();
        for (Map<String, Object> call : usage.recent("chat", TELEMETRY_SAMPLE)) {
            long ms = number(call.get("ms"));
            if (ms <= 0) {
                continue;
            }
            out.computeIfAbsent(String.valueOf(call.get("endpoint")), key -> new ArrayList<>()).add(ms);
        }
        return out;
    }

    /**
     * The endpoints a run pings: the ids the caller names, or every endpoint whose id starts with
     * "ollama" - the family the index ships with. An index that holds none of them is pinged whole,
     * so a run still measures the hosts that exist.
     */
    private List<LlmEndpoints.LlmEndpoint> choose(List<String> ids) {
        List<LlmEndpoints.LlmEndpoint> all = endpoints.all();
        List<LlmEndpoints.LlmEndpoint> chosen = new ArrayList<>();
        if (ids != null && !ids.isEmpty()) {
            for (LlmEndpoints.LlmEndpoint endpoint : all) {
                for (String id : ids) {
                    if (id != null && endpoint.id().equalsIgnoreCase(id.trim())) {
                        chosen.add(endpoint);
                    }
                }
            }
            return chosen;
        }
        for (LlmEndpoints.LlmEndpoint endpoint : all) {
            if (inFamily(endpoint.id())) {
                chosen.add(endpoint);
            }
        }
        return chosen.isEmpty() ? all : chosen;
    }

    /** One endpoint pinged repeats times on its own chat model; the fastest answer is kept. */
    private Map<String, Object> ping(LlmEndpoints.LlmEndpoint endpoint, String probe, int repeats,
                                     Map<String, Object> listed) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("endpoint", endpoint.id());
        row.put("label", endpoint.label());
        row.put("baseUrl", endpoint.baseUrl());
        String model = endpoint.chatModel();
        List<Long> times = new ArrayList<>();
        boolean ok = true;
        boolean switched = false;
        String error = "";
        String answer = "";
        for (int i = 0; i < repeats; i++) {
            long start = System.nanoTime();
            try {
                // a ping is recorded under its own operation, so it never becomes a chat timing
                answer = ollama.ping(endpoint, model, probe);
                times.add((System.nanoTime() - start) / 1_000_000L);
            } catch (RuntimeException failure) {
                // a host that does not serve the configured model is not a host that is down: an
                // Ollama installed on this machine carries its own models, so the ping moves to one
                // the host listed and the run starts again on it
                String served = firstModel(listed, model);
                if (!switched && !served.isBlank()) {
                    switched = true;
                    model = served;
                    times.clear();
                    i = -1;
                    row.put("note", "the configured model was not served, pinged with " + served);
                    continue;
                }
                ok = false;
                error = String.valueOf(failure.getMessage());
                break;
            }
        }
        long best = times.isEmpty() ? 0L : times.stream().mapToLong(Long::longValue).min().orElse(0L);
        row.put("model", model);
        row.put("ok", ok);
        row.put("ms", best);
        row.put("runs", times);
        if (!answer.isBlank()) {
            row.put("answer", answer.length() > 80 ? answer.substring(0, 80) : answer);
        }
        if (!ok) {
            row.put("error", error);
        }
        return row;
    }

    /**
     * What one host serves, as JSON: the models it names for chat and embeddings, and the ids it
     * lists itself. A host that cannot be listed still appears, with the models it was given.
     */
    /**
     * The first chat model a host listed that is not the one that just failed, so a ping can move to a
     * model the host actually serves. An embedding model is skipped, and a host that listed nothing
     * answers blank.
     */
    private static String firstModel(Map<String, Object> listed, String failed) {
        if (listed == null || !(listed.get("models") instanceof List<?> models)) {
            return "";
        }
        for (Object model : models) {
            String id = model == null ? "" : String.valueOf(model).trim();
            if (!id.isEmpty() && !id.equalsIgnoreCase(failed)
                    && !id.toLowerCase(Locale.ROOT).contains("embed")) {
                return id;
            }
        }
        return "";
    }

    private Map<String, Object> modelList(LlmEndpoints.LlmEndpoint endpoint) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("endpoint", endpoint.id());
        row.put("label", endpoint.label());
        row.put("baseUrl", endpoint.baseUrl());
        row.put("chatModel", endpoint.chatModel());
        row.put("embeddingModel", endpoint.embeddingModel());
        List<String> served = new ArrayList<>();
        String error = "";
        try {
            served = ollama.listModels(endpoint);
        } catch (RuntimeException failure) {
            error = String.valueOf(failure.getMessage());
        }
        row.put("models", served);
        row.put("listed", !served.isEmpty());
        if (!error.isBlank()) {
            row.put("error", error);
        }
        return row;
    }

    /** Every ping as one plain-text table, so a report can quote the run as it is. */
    private static String table(List<Map<String, Object>> rows) {
        StringBuilder text = new StringBuilder();
        text.append(String.format("%-4s %-16s %-24s %8s %8s %7s %6s  %s%n",
                "rank", "endpoint", "model", "ping", "usage", "calls", "score", "status"));
        for (Map<String, Object> row : rows) {
            text.append(String.format("%-4s %-16s %-24s %8s %8s %7s %6s  %s%n",
                    row.get("rank") == null ? "-" : String.valueOf(row.get("rank")),
                    row.get("endpoint"),
                    row.get("model"),
                    row.get("ms"),
                    row.get("usageMs") == null ? "-" : row.get("usageMs"),
                    row.get("usageCalls"),
                    row.get("score"),
                    Boolean.TRUE.equals(row.get("ok"))
                            ? "ok" : "failed: " + row.get("error")));
        }
        return text.toString().stripTrailing();
    }

    /** A value read as a long, with a missing one read as zero. */
    private static long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }
}
