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
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * Everything that crosses the persona network, kept in Elasticsearch: the user's request as it
 * arrived, every batch a long request was cut into, the plan the personas were given, each persona's
 * own prompt and its answer, the coordinator's merge, and the answer the caller got. One document per
 * event in knowledge_network_log, all of them carrying the same turn id, so one query reads a turn
 * back from the request to the response.
 *
 * The index is written as the turn runs, not after it: a turn that fails halfway still shows how far
 * it got. A write that fails is logged and the turn carries on - the trail is a record, never a
 * dependency. tactical.network.log-enabled turns it off, log-chars cuts one stored text.
 */
@Service
public class NetworkLog {

    /** Where every event of every turn is kept. */
    public static final String INDEX = "knowledge_network_log";

    private static final Logger log = LoggerFactory.getLogger(NetworkLog.class);

    private final EsClient es;
    private final ObjectMapper mapper;
    private final boolean enabled;
    private final int maxChars;

    /** Wires the cluster and the two settings: log-enabled and log-chars. */
    public NetworkLog(EsClient es, ObjectMapper mapper, Environment env) {
        this.es = es;
        this.mapper = mapper;
        this.enabled = env.getProperty("tactical.network.log-enabled", Boolean.class, true);
        this.maxChars = Math.max(500, env.getProperty("tactical.network.log-chars", Integer.class, 8000));
    }

    /** Opens one turn: the id every event of it carries. */
    public String begin() {
        return "n_" + Instant.now().toEpochMilli() + "_" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Files one event of a turn: its kind (request, chunk, assembled, plan, persona, synthesis or
     * response), the persona it belongs to when it belongs to one, the text, and whatever else the
     * event carries.
     */
    public void write(String turn, String conversation, String kind, String persona, String content,
                      Map<String, Object> extra) {
        if (!enabled) {
            return;
        }
        try {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("turn", text(turn));
            doc.put("conversation", text(conversation));
            doc.put("kind", text(kind));
            doc.put("persona", text(persona));
            doc.put("chars", content == null ? 0 : content.length());
            doc.put("content", clip(content));
            doc.put("created_at", Instant.now().getEpochSecond());
            if (extra != null) {
                for (Map.Entry<String, Object> entry : extra.entrySet()) {
                    if (entry.getValue() != null) {
                        doc.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
            }
            String id = text(turn) + "_" + text(kind) + "_" + Instant.now().toEpochMilli() + "_"
                    + UUID.randomUUID().toString().substring(0, 6);
            es.raw("PUT", "/" + INDEX + "/_doc/" + EsClient.enc(id), doc);
        } catch (RuntimeException error) {
            log.warn("A network log event could not be written: {}", error.getMessage());
        }
    }

    /**
     * The trail back: the events of one conversation, of one kind or of one turn, newest first. With
     * none of the three named it answers the newest events of the whole index.
     */
    public Map<String, Object> read(String conversation, String kind, String turn, Integer limit) {
        int size = limit == null || limit <= 0 ? 200 : Math.min(limit, 1000);
        List<Map<String, Object>> filters = new ArrayList<>();
        if (!text(conversation).isEmpty()) {
            filters.add(Map.of("term", Map.of("conversation.keyword", text(conversation))));
        }
        if (!text(kind).isEmpty()) {
            filters.add(Map.of("term", Map.of("kind.keyword", text(kind))));
        }
        if (!text(turn).isEmpty()) {
            filters.add(Map.of("term", Map.of("turn.keyword", text(turn))));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", size);
        body.put("sort", List.of(Map.of("created_at", Map.of("order", "desc"))));
        body.put("query", filters.isEmpty()
                ? Map.of("match_all", Map.of())
                : Map.of("bool", Map.of("filter", filters)));
        List<Map<String, Object>> events = new ArrayList<>();
        long total = 0L;
        EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", body);
        if (response.ok()) {
            total = response.body().path("hits").path("total").path("value").asLong(0);
            for (JsonNode hit : response.body().path("hits").path("hits")) {
                events.add(source(hit));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("index", INDEX);
        out.put("total", total);
        out.put("count", events.size());
        out.put("events", events);
        out.put("note", "kind is request, chunk, assembled, plan, persona, synthesis, project, projects or "
                + "response; turn is every event of one call. Newest first, so a turn reads from response "
                + "to request.");
        return out;
    }

    /** One stored event, whether it arrived as _source or as a bare hit. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> source(JsonNode node) {
        JsonNode source = node.has("_source") ? node.path("_source") : node;
        return mapper.convertValue(source, Map.class);
    }

    /** One text as it is stored: cut to the configured size, its full length kept in chars. */
    private String clip(String content) {
        if (content == null) {
            return "";
        }
        return content.length() > maxChars ? content.substring(0, maxChars) : content;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
