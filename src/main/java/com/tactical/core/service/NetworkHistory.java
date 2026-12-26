package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The network's memory of its own turns. Each completed turn is one document in
 * knowledge_network_turns, filed under the key of the prompt it answered - the words of that prompt,
 * lowercased and hashed with their length - so the same request can be recognised when it comes back.
 *
 * The coordinator's answer carries that memory: how often this request was processed before, what the
 * last run cost in time and produced in characters and tokens, the fastest run and the longest answer
 * on record, and the score the genetic layer gave the genome that answered it. Nothing here feeds back
 * into the plan; it is reported, so a repeated request is answered with its own history in hand.
 */
@Service
public class NetworkHistory {

    /** Where every completed turn is kept. */
    public static final String INDEX = "knowledge_network_turns";

    private static final Logger log = LoggerFactory.getLogger(NetworkHistory.class);

    /** How the same request was answered before: how often, how fast, and what it produced. */
    public record Previous(int runs, long lastAt, long lastTookMs, long bestTookMs, int lastChars, int bestChars,
                           int lastTokens, String lastConversation, String lastModel, double lastScore,
                           boolean lastSuccess) {
    }

    private final EsClient es;
    private final ObjectMapper mapper;

    /** Wires the cluster the turns are kept in and the mapper that reads them back. */
    public NetworkHistory(EsClient es, ObjectMapper mapper) {
        this.es = es;
        this.mapper = mapper;
    }

    /**
     * The key a prompt is filed under: its words, lowercased with every run of whitespace collapsed,
     * hashed together with its length. The same request written with different spacing is the same
     * key, and two different requests are not.
     */
    public static String key(String prompt) {
        String normal = normalise(prompt);
        if (normal.isEmpty()) {
            return "";
        }
        String head = normal.length() > 400 ? normal.substring(0, 400) : normal;
        return "p_" + Integer.toHexString(head.hashCode()) + "-" + head.length();
    }

    /**
     * How this request was answered before, or null when it was never through the network. The newest
     * run is the one reported in full; the fastest run and the longest answer are taken over all of
     * them, so a slow first attempt does not hide a fast later one.
     */
    public Previous previous(String promptKey) {
        if (promptKey == null || promptKey.isBlank()) {
            return null;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 20);
        body.put("sort", List.of(Map.of("created_at", Map.of("order", "desc"))));
        body.put("query", Map.of("term", Map.of("prompt_key.keyword", promptKey)));
        EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", body);
        if (response.status() == 404 || !response.ok()) {
            return null;
        }
        JsonNode hits = response.body().path("hits").path("hits");
        if (hits.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode hit : hits) {
            rows.add(source(hit));
        }
        Map<String, Object> last = rows.get(0);
        long bestTook = Long.MAX_VALUE;
        int bestChars = 0;
        for (Map<String, Object> row : rows) {
            bestTook = Math.min(bestTook, number(row.get("tookMs")));
            bestChars = Math.max(bestChars, (int) number(row.get("chars")));
        }
        return new Previous(rows.size(), number(last.get("created_at")), number(last.get("tookMs")),
                bestTook == Long.MAX_VALUE ? 0L : bestTook, (int) number(last.get("chars")), bestChars,
                (int) number(last.get("tokens")), text(last.get("conversation")), text(last.get("model")),
                decimal(last.get("score")), Boolean.TRUE.equals(last.get("success")));
    }

    /**
     * Files one completed turn under its prompt key. A turn that cannot be written is logged and the
     * answer is not affected: the memory is a report, never a dependency.
     */
    public void record(String promptKey, String prompt, Map<String, Object> turn) {
        if (promptKey == null || promptKey.isBlank()) {
            return;
        }
        try {
            Map<String, Object> doc = new LinkedHashMap<>(turn);
            doc.put("prompt_key", promptKey);
            doc.put("prompt", prompt == null ? "" : (prompt.length() > 400 ? prompt.substring(0, 400) : prompt));
            doc.put("created_at", Instant.now().getEpochSecond());
            String id = "t_" + Instant.now().toEpochMilli() + "_" + Integer.toHexString(promptKey.hashCode());
            es.require(es.raw("PUT", "/" + INDEX + "/_doc/" + EsClient.enc(id) + "?refresh=true", doc),
                    "PUT /" + INDEX + "/_doc/" + id);
        } catch (RuntimeException error) {
            log.warn("A network turn could not be recorded: {}", error.getMessage());
        }
    }

    /** One stored turn, whether it arrived as _source or as a bare hit. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> source(JsonNode node) {
        JsonNode source = node.has("_source") ? node.path("_source") : node;
        return mapper.convertValue(source, Map.class);
    }

    /** A prompt as its key reads it: lowercased, every run of whitespace turned into one space. */
    private static String normalise(String prompt) {
        StringBuilder out = new StringBuilder();
        boolean space = false;
        for (char character : (prompt == null ? "" : prompt.toLowerCase(Locale.ROOT)).toCharArray()) {
            if (Character.isWhitespace(character)) {
                space = out.length() > 0;
                continue;
            }
            if (space) {
                out.append(' ');
                space = false;
            }
            out.append(character);
        }
        return out.toString();
    }

    private static long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static double decimal(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
