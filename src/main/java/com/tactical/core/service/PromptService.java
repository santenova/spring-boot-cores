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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Prompt templates with a version history. One document per prompt holds every revision, in the
 * order it was written, and the number of the one that is active. A revision is only ever
 * appended and the active one only ever pointed at, so editing a prompt is a new version and
 * going back is one call rather than a rewrite - which is what makes a prompt safe to change.
 */
@Service
public class PromptService {

    /** One document per prompt, its slug as the document id, its revisions inside it. */
    public static final String PROMPT_INDEX = "knowledge_prompts";

    /** The metadata an edit may replace; the revisions are only ever appended. */
    private static final List<String> EDITABLE = List.of("name", "description", "category", "tags");

    private static final Logger log = LoggerFactory.getLogger(PromptService.class);

    private final EsClient es;
    private final ObjectMapper mapper;

    /** Wires the cluster and the JSON mapper the stored documents are read with. */
    public PromptService(EsClient es, ObjectMapper mapper) {
        this.es = es;
        this.mapper = mapper;
    }

    /**
     * The prompt index, created on first use. The revisions are left unmapped on purpose: a
     * revision carries its own text, note and stamp, and mapping them would only reject a shape
     * nobody declared up front.
     */
    public void ensureIndex() {
        if (es.raw("HEAD", "/" + EsClient.enc(PROMPT_INDEX), null).status() == 200) {
            return;
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("id", Map.of("type", "keyword"));
        properties.put("name", Map.of("type", "text", "fields", Map.of("keyword", Map.of("type", "keyword"))));
        properties.put("description", Map.of("type", "text"));
        properties.put("category", Map.of("type", "keyword"));
        properties.put("tags", Map.of("type", "keyword"));
        properties.put("active", Map.of("type", "integer"));
        properties.put("versions", Map.of("type", "object", "enabled", false));
        properties.put("created", Map.of("type", "date"));
        properties.put("updated", Map.of("type", "date"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("settings", Map.of("number_of_shards", 1, "number_of_replicas", 0));
        body.put("mappings", Map.of("properties", properties));
        EsClient.EsResponse response = es.raw("PUT", "/" + EsClient.enc(PROMPT_INDEX), body);
        if (!response.ok() && !EsClient.reason(response.body()).contains("already_exists")) {
            throw new ApiException(response.status(),
                    "Could not create " + PROMPT_INDEX + ": " + EsClient.reason(response.body()));
        }
    }

    /** Every stored prompt, newest change first: a preview of the active revision, not its text. */
    public Map<String, Object> list() {
        ensureIndex();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 500);
        body.put("query", Map.of("match_all", Map.of()));
        body.put("sort", List.of(Map.of("updated", Map.of("order", "desc", "unmapped_type", "date"))));
        JsonNode json = es.require(es.raw("POST", "/" + PROMPT_INDEX + "/_search", body), "List prompts");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode hit : json.path("hits").path("hits")) {
            JsonNode source = hit.path("_source");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", source.path("id").asText(hit.path("_id").asText("")));
            row.put("name", source.path("name").asText(""));
            row.put("description", source.path("description").asText(""));
            row.put("category", source.path("category").asText(""));
            row.put("tags", values(source.path("tags")));
            row.put("versions", source.path("versions").size());
            row.put("active", source.path("active").asInt(0));
            row.put("preview", preview(active(source.path("versions"), source.path("active").asInt(0))));
            row.put("updated", source.path("updated").asText(""));
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("index", PROMPT_INDEX);
        out.put("count", rows.size());
        out.put("prompts", rows);
        return out;
    }

    /** One prompt with every revision it ever had, exactly as it was stored. */
    public Map<String, Object> get(String id) {
        ensureIndex();
        EsClient.EsResponse response = es.raw("GET", "/" + PROMPT_INDEX + "/_doc/" + EsClient.enc(id), null);
        if (response.status() == 404) {
            throw new ApiException(404, "No prompt \"" + id + "\" - GET /api/prompts lists the stored ones");
        }
        return map(es.require(response, "Read prompt").path("_source"));
    }

    /**
     * Stores a new prompt with its first revision. The id comes from the body when it has one and
     * from the name otherwise, slugged either way; the text of that first revision is required,
     * because a prompt with no text has nothing to version.
     */
    public Map<String, Object> create(Map<String, Object> body) {
        ensureIndex();
        Map<String, Object> request = body == null ? Map.of() : body;
        Object named = request.get("id") == null ? request.get("name") : request.get("id");
        String id = slug(named);
        if (id.isBlank()) {
            throw new ApiException(400, "A prompt needs a name or an id");
        }
        String content = text(request.get("content"));
        if (content.isBlank()) {
            throw new ApiException(400, "A prompt needs its text in content");
        }
        if (es.raw("HEAD", "/" + PROMPT_INDEX + "/_doc/" + EsClient.enc(id), null).status() == 200) {
            throw new ApiException(409, "Prompt \"" + id + "\" already exists - POST /api/prompts/"
                    + id + "/versions to add a version");
        }
        String now = Instant.now().toString();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", id);
        doc.put("name", text(request.get("name")).isBlank() ? id : text(request.get("name")));
        doc.put("description", text(request.get("description")));
        doc.put("category", text(request.get("category")));
        doc.put("tags", strings(request.get("tags")));
        doc.put("active", 1);
        doc.put("versions", new ArrayList<>(List.of(revision(1, content, text(request.get("note")), now))));
        doc.put("created", now);
        doc.put("updated", now);
        store(id, doc);
        return doc;
    }

    /** Replaces the metadata of a prompt: its name, description, category and tags, not its text. */
    public Map<String, Object> update(String id, Map<String, Object> body) {
        Map<String, Object> doc = get(id);
        Map<String, Object> patch = body == null ? Map.of() : body;
        if (patch.containsKey("id") && !slug(patch.get("id")).equals(String.valueOf(doc.get("id")))) {
            throw new ApiException(400, "A prompt id cannot be changed - delete it and create the new one");
        }
        for (String field : EDITABLE) {
            if (patch.containsKey(field)) {
                doc.put(field, "tags".equals(field) ? strings(patch.get(field)) : patch.get(field));
            }
        }
        doc.put("updated", Instant.now().toString());
        store(id, doc);
        return doc;
    }

    /** Removes a prompt and every revision it kept; there is no archive. */
    public Map<String, Object> delete(String id) {
        ensureIndex();
        EsClient.EsResponse response = es.raw("DELETE",
                "/" + PROMPT_INDEX + "/_doc/" + EsClient.enc(id) + "?refresh=true", null);
        if (response.status() == 404) {
            throw new ApiException(404, "No prompt \"" + id + "\"");
        }
        if (!response.ok()) {
            throw new ApiException(response.status(),
                    "Could not delete " + id + ": " + EsClient.reason(response.body()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", id);
        return out;
    }

    /** Every revision of one prompt, newest first, each with its text and its note. */
    public Map<String, Object> versions(String id) {
        Map<String, Object> doc = get(id);
        List<Map<String, Object>> revisions = revisions(doc);
        List<Map<String, Object>> newestFirst = new ArrayList<>(revisions);
        java.util.Collections.reverse(newestFirst);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", doc.get("id"));
        out.put("name", doc.get("name"));
        out.put("count", revisions.size());
        out.put("active", number(doc.get("active"), revisions.isEmpty() ? 0 : revisions.size()));
        out.put("versions", newestFirst);
        return out;
    }

    /** One revision of one prompt, by its number. */
    public Map<String, Object> version(String id, int version) {
        Map<String, Object> doc = get(id);
        for (Map<String, Object> entry : revisions(doc)) {
            if (number(entry.get("version"), 0) == version) {
                Map<String, Object> out = new LinkedHashMap<>(entry);
                out.put("id", doc.get("id"));
                out.put("name", doc.get("name"));
                out.put("active", number(doc.get("active"), 0) == version);
                return out;
            }
        }
        throw new ApiException(404, "No version " + version + " of prompt \"" + id
                + "\" - GET /api/prompts/" + id + "/versions lists the ones it has");
    }

    /** The revision a caller uses when it does not name one: the active one, text included. */
    public Map<String, Object> active(String id) {
        Map<String, Object> doc = get(id);
        int wanted = number(doc.get("active"), 0);
        for (Map<String, Object> entry : revisions(doc)) {
            if (number(entry.get("version"), 0) == wanted) {
                Map<String, Object> out = new LinkedHashMap<>(entry);
                out.put("id", doc.get("id"));
                out.put("name", doc.get("name"));
                out.put("description", doc.get("description"));
                out.put("active", true);
                return out;
            }
        }
        throw new ApiException(404, "Prompt \"" + id + "\" has no active revision");
    }

    /**
     * Appends a revision and, unless the body says activate false, makes it the active one. The
     * revision before it is kept, so this is an edit that can be undone rather than a rewrite.
     */
    public Map<String, Object> addVersion(String id, Map<String, Object> body) {
        Map<String, Object> doc = get(id);
        Map<String, Object> request = body == null ? Map.of() : body;
        String content = text(request.get("content"));
        if (content.isBlank()) {
            throw new ApiException(400, "A version needs its text in content");
        }
        List<Map<String, Object>> revisions = revisions(doc);
        int next = 1;
        for (Map<String, Object> entry : revisions) {
            next = Math.max(next, number(entry.get("version"), 0) + 1);
        }
        String now = Instant.now().toString();
        revisions.add(revision(next, content, text(request.get("note")), now));
        doc.put("versions", revisions);
        boolean activate = !Boolean.FALSE.equals(request.get("activate"));
        if (activate) {
            doc.put("active", next);
        }
        doc.put("updated", now);
        store(id, doc);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("version", next);
        out.put("active", number(doc.get("active"), next));
        out.put("versions", revisions.size());
        out.put("updated", now);
        return out;
    }

    /**
     * Points a prompt back at a revision it already has. Nothing is written to the history, so a
     * rollback is itself undoable: the version it left stays where it was.
     */
    public Map<String, Object> activate(String id, Map<String, Object> body) {
        Map<String, Object> doc = get(id);
        Map<String, Object> request = body == null ? Map.of() : body;
        int wanted = number(request.get("version"), 0);
        if (wanted <= 0) {
            throw new ApiException(400, "Name the version to activate, such as {\"version\":2}");
        }
        Map<String, Object> found = null;
        for (Map<String, Object> entry : revisions(doc)) {
            if (number(entry.get("version"), 0) == wanted) {
                found = entry;
                break;
            }
        }
        if (found == null) {
            throw new ApiException(404, "No version " + wanted + " of prompt \"" + id
                    + "\" - GET /api/prompts/" + id + "/versions lists the ones it has");
        }
        String now = Instant.now().toString();
        doc.put("active", wanted);
        doc.put("updated", now);
        store(id, doc);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("active", wanted);
        out.put("version", found);
        out.put("updated", now);
        return out;
    }

    /** One revision as it is stored: its number, its text, its note and the second it was added. */
    private static Map<String, Object> revision(int number, String content, String note, String created) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", number);
        out.put("content", content);
        out.put("chars", content.length());
        if (!note.isBlank()) {
            out.put("note", note);
        }
        out.put("created", created);
        return out;
    }

    /** Writes one prompt document, refreshed, so the next call reads what this one wrote. */
    private void store(String id, Map<String, Object> doc) {
        EsClient.EsResponse response = es.raw("PUT",
                "/" + PROMPT_INDEX + "/_doc/" + EsClient.enc(id) + "?refresh=true", doc);
        if (!response.ok()) {
            throw new ApiException(response.status(),
                    "Could not store " + id + ": " + EsClient.reason(response.body()));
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

    /** A tag list from an array or from a comma-separated string, lowercased and de-duplicated. */
    private static List<String> strings(Object value) {
        List<String> out = new ArrayList<>();
        List<Object> raw = new ArrayList<>();
        if (value instanceof List<?> rows) {
            raw.addAll(rows);
        } else if (!text(value).isBlank()) {
            for (String part : text(value).split(",")) {
                raw.add(part);
            }
        }
        for (Object row : raw) {
            String tag = text(row).toLowerCase(Locale.ROOT);
            if (!tag.isBlank() && !out.contains(tag)) {
                out.add(tag);
            }
        }
        return out;
    }

    /** A whole number from a body field, which may arrive as a number or as a string. */
    private static int number(Object value, int fallback) {
        if (value instanceof Number given) {
            return given.intValue();
        }
        try {
            return Integer.parseInt(text(value));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /** The first line of a revision, short enough for a list. */
    private static String preview(JsonNode revision) {
        String content = revision.path("content").asText("").replaceAll("\\s+", " ").trim();
        return content.length() > 140 ? content.substring(0, 140) + "..." : content;
    }

    /** The revision a stored document's active number points at, or a missing node. */
    private static JsonNode active(JsonNode versions, int active) {
        for (JsonNode entry : versions) {
            if (entry.path("version").asInt(0) == active) {
                return entry;
            }
        }
        return versions.size() > 0 ? versions.get(versions.size() - 1) : versions;
    }

    /** The stored revisions of a prompt, as mutable maps, in the order they were written. */
    private static List<Map<String, Object>> revisions(Map<String, Object> doc) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (doc.get("versions") instanceof List<?> stored) {
            for (Object entry : stored) {
                if (entry instanceof Map<?, ?> row) {
                    out.add(stringKeys(row));
                }
            }
        }
        return out;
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

    /** One stored document as a mutable map, which is what an edit patches. */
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
