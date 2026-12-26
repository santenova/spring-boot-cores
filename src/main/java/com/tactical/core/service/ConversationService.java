package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Conversations, kept in the cluster in the OpenAI shape: an id starting conv_, the object name
 * conversation, created_at in epoch seconds, a metadata map and the messages in the order they
 * were added. The cluster is the store, so a conversation outlives a restart and every instance
 * of the service sees the same one.
 */
@Service
public class ConversationService {

    /** The index the conversations live in, created by the first write. */
    public static final String INDEX = "knowledge_conversations";

    private final EsClient es;
    private final ObjectMapper mapper;

    /** Wires the cluster client and the mapper that reads a stored document back. */
    public ConversationService(EsClient es, ObjectMapper mapper) {
        this.es = es;
        this.mapper = mapper;
    }

    /**
     * Creates a conversation: a fresh conv_ id, the metadata sent, the messages given and, when
     * the last of them is the user's, the answer that voice gave to it.
     */
    public Map<String, Object> create(Map<String, Object> metadata, List<Map<String, Object>> messages,
                                      ConversationChat.Reply reply) {
        return create(metadata, messages, reply, newId());
    }

    /**
     * Creates a conversation under an id the caller made first, so a network turn can be answered
     * before the document exists and still be filed under the id the client reads back.
     */
    public Map<String, Object> create(Map<String, Object> metadata, List<Map<String, Object>> messages,
                                      ConversationChat.Reply reply, String id) {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", id);
        doc.put("object", "conversation");
        doc.put("created_at", now);
        doc.put("metadata", metadata == null ? new LinkedHashMap<>() : metadata);
        doc.put("messages", answered(turns(messages, now), reply, now));
        voice(doc, reply);
        doc.put("updated_at", now);
        write(doc);
        return doc;
    }

    /** A fresh conversation id, so a caller can answer the first turn before the document is written. */
    public static String newId() {
        return "conv_" + UUID.randomUUID().toString().replace("-", "");
    }

    /** One conversation by id, empty when nothing is stored under it. */
    public Optional<Map<String, Object>> find(String id) {
        EsClient.EsResponse response = es.raw("GET", path(id), null);
        if (response.status() == 404) {
            return Optional.empty();
        }
        if (!response.ok()) {
            throw new ApiException(response.status(), "GET " + path(id) + " failed: " + EsClient.reason(response.body()));
        }
        return Optional.of(source(response.body()));
    }

    /** The newest conversations first, which is the order the list envelope reports. */
    public List<Map<String, Object>> list(int limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", Math.max(1, Math.min(limit, 100)));
        body.put("sort", List.of(Map.of("created_at", Map.of("order", "desc"))));
        body.put("query", Map.of("match_all", Map.of()));
        EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", body);
        if (response.status() == 404) {
            return List.of();
        }
        if (!response.ok()) {
            throw new ApiException(response.status(),
                    "POST /" + INDEX + "/_search failed: " + EsClient.reason(response.body()));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode hit : response.body().path("hits").path("hits")) {
            out.add(source(hit));
        }
        return out;
    }

    /**
     * The turns a stored conversation already holds, in the order they were added, so a follow-up
     * is answered with the whole exchange in front of it. A conversation that carries none reads
     * as an empty thread.
     */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> thread(Map<String, Object> conversation) {
        Object stored = conversation.get("messages");
        return stored instanceof List<?> list ? (List<Map<String, Object>>) list : new ArrayList<>();
    }

    /**
     * Grows the conversation: the metadata map replaces the stored one when the body sends it, and
     * the turns the body carries are appended after the ones already there, so a client sends only
     * the new turn and never the whole thread again. The answer to the last of them is appended
     * behind them.
     */
    public Optional<Map<String, Object>> update(String id, Map<String, Object> metadata,
                                                List<Map<String, Object>> messages,
                                                ConversationChat.Reply reply) {
        Optional<Map<String, Object>> stored = find(id);
        if (stored.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> doc = stored.get();
        long now = Instant.now().getEpochSecond();
        if (metadata != null) {
            doc.put("metadata", metadata);
        }
        if (messages != null) {
            List<Map<String, Object>> merged = new ArrayList<>(thread(doc));
            merged.addAll(answered(turns(messages, now), reply, now));
            doc.put("messages", merged);
        }
        voice(doc, reply);
        doc.put("updated_at", now);
        write(doc);
        return Optional.of(doc);
    }

    /** Removes a conversation; false when the id was never stored. */
    public boolean delete(String id) {
        EsClient.EsResponse response = es.raw("DELETE", path(id) + "?refresh=true", null);
        if (response.status() == 404) {
            return false;
        }
        if (!response.ok()) {
            throw new ApiException(response.status(),
                    "DELETE " + path(id) + " failed: " + EsClient.reason(response.body()));
        }
        return "deleted".equals(response.body().path("result").asText());
    }

    /**
     * The stored turns with the answer appended when a reply was produced, so a conversation read
     * back holds the exchange rather than only what the caller sent.
     */
    private static List<Map<String, Object>> answered(List<Map<String, Object>> messages,
                                                      ConversationChat.Reply reply, long now) {
        if (reply == null || reply.answer() == null || reply.answer().isBlank()) {
            return messages;
        }
        Map<String, Object> turn = new LinkedHashMap<>();
        turn.put("role", "assistant");
        turn.put("content", reply.answer());
        turn.put("created_at", now);
        if (reply.persona() != null) {
            turn.put("persona", reply.persona());
        }
        messages.add(turn);
        return messages;
    }

    /** The voice recorded on the document: the persona, its name, why that one and the model. */
    private static void voice(Map<String, Object> doc, ConversationChat.Reply reply) {
        if (reply == null) {
            return;
        }
        doc.put("persona", reply.persona());
        doc.put("persona_name", reply.personaName());
        doc.put("persona_reason", reply.reason());
        doc.put("model", reply.model());
    }

    /** Writes the whole document under its own id, readable on the next call. */
    private void write(Map<String, Object> doc) {
        String id = String.valueOf(doc.get("id"));
        es.require(es.raw("PUT", path(id) + "?refresh=true", doc), "PUT " + path(id));
    }

    /** The document path of one conversation. */
    private String path(String id) {
        return "/" + INDEX + "/_doc/" + EsClient.enc(id);
    }

    /** The stored fields, whether the document arrived as _source or as a bare hit. */
    private Map<String, Object> source(JsonNode node) {
        JsonNode source = node.has("_source") ? node.path("_source") : node;
        return mapper.convertValue(source, Map.class);
    }

    /**
     * The turns as they are stored: role and content exactly as sent, each stamped with the
     * second it was added, so a client can order them without trusting the array order alone.
     */
    private List<Map<String, Object>> turns(List<Map<String, Object>> messages, long now) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (messages == null) {
            return out;
        }
        for (Map<String, Object> message : messages) {
            Map<String, Object> turn = new LinkedHashMap<>(message);
            turn.putIfAbsent("created_at", now);
            out.add(turn);
        }
        return out;
    }
}
