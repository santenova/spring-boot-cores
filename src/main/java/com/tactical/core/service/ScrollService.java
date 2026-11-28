package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Indice scrolling: a whole index read a page at a time. The first call opens a cursor on the
 * cluster, every call after it asks for the next page, and the cursor is released when the reader
 * is done. The pages come from one snapshot, so nothing shifts under a reader, and the ten
 * thousand document window of from/size does not apply: a scroll reaches the last document of any
 * index. A cursor lives on the cluster for its keep-alive, so clearing it when the reader stops
 * early is what keeps a snapshot from being held for nothing.
 */
@Service
public class ScrollService {

    /** Largest page one call may ask for: the cluster keeps the whole page in memory. */
    private static final int MAX_SIZE = 1000;

    /** The fields a plain text query is matched against, the most telling first. */
    private static final List<String> FIELDS = List.of(
            "title^2", "name^2", "summary", "snippet", "content", "description", "abstract");

    /** An index name, a wildcard or a comma list: what the cluster accepts in a search path. */
    private static final Pattern INDEX = Pattern.compile("[a-z0-9_.,*+-]{1,512}");

    /** A keep-alive the cluster understands, such as 30s, 1m or 1h. */
    private static final Pattern TTL = Pattern.compile("[0-9]{1,6}(ms|s|m|h|d)");

    private final EsClient es;
    private final ObjectMapper mapper;

    /** Wires the cluster client and the mapper the source documents are read with. */
    public ScrollService(EsClient es, ObjectMapper mapper) {
        this.es = es;
        this.mapper = mapper;
    }

    /**
     * Opens a cursor: the first page, and the id every next page is asked with. A body that names
     * no query reads the index from the first document on; a query is either text matched against
     * the usual fields, or a whole Elasticsearch query under esQuery.
     */
    public Map<String, Object> open(Map<String, Object> body) {
        String index = text(body.get("index"));
        if (!INDEX.matcher(index).matches()) {
            throw new ApiException(400, "An index is required and it has to look like one: GET /api/cores "
                    + "lists them, and a wildcard or a comma list is accepted");
        }
        int size = size(body.get("size"));
        String ttl = ttl(body.get("ttl"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("size", size);
        payload.put("sort", List.of("_doc"));
        payload.put("query", query(body));
        JsonNode answer = es.post("/" + index + "/_search?scroll=" + ttl, payload);
        Map<String, Object> page = page(answer, true);
        page.put("index", index);
        page.put("size", size);
        page.put("ttl", ttl);
        return page;
    }

    /** The next page of an open cursor: the same call the first page started, one page further. */
    public Map<String, Object> next(Map<String, Object> body) {
        String id = text(body.get("scrollId"));
        if (id.isBlank()) {
            throw new ApiException(400, "A scrollId is required: the page before it carries one");
        }
        String ttl = ttl(body.get("ttl"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("scroll", ttl);
        payload.put("scroll_id", id);
        JsonNode answer = es.post("/_search/scroll", payload);
        Map<String, Object> page = page(answer, false);
        page.put("ttl", ttl);
        return page;
    }

    /**
     * Releases a cursor, so the cluster drops the snapshot instead of holding it until the keep
     * alive runs out. A cursor that already expired is not an error: it is gone either way.
     */
    public Map<String, Object> clear(Map<String, Object> body) {
        String id = text(body.get("scrollId"));
        if (id.isBlank()) {
            throw new ApiException(400, "A scrollId is required");
        }
        EsClient.EsResponse response = es.raw("DELETE", "/_search/scroll", Map.of("scroll_id", List.of(id)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scroll_id", id);
        out.put("cleared", response.ok());
        if (!response.ok()) {
            out.put("note", "the cursor was already gone: " + EsClient.reason(response.body()));
        }
        return out;
    }

    /** One page in the shape the API answers with: the cursor, the documents, and whether it ended. */
    private Map<String, Object> page(JsonNode answer, boolean first) {
        JsonNode hits = answer.path("hits");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode hit : hits.path("hits")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("index", hit.path("_index").asText(""));
            row.put("id", hit.path("_id").asText(""));
            row.put("source", mapper.convertValue(hit.path("_source"), Map.class));
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scroll_id", answer.path("_scroll_id").asText(""));
        out.put("hits", rows);
        out.put("returned", rows.size());
        out.put("total", hits.path("total").path("value").asLong(0));
        out.put("hasMore", !rows.isEmpty());
        out.put("done", rows.isEmpty());
        out.put("tookMs", answer.path("took").asLong(0));
        out.put("note", first
                ? "POST the scroll_id to /api/scroll/next for the next page, and to /api/scroll/clear when you stop early"
                : "an empty page ends the cursor: POST the scroll_id to /api/scroll/clear to release it now");
        return out;
    }

    /** The query of the first page: raw esQuery, else the text over the usual fields, else all. */
    private Object query(Map<String, Object> body) {
        Object raw = body.get("esQuery");
        if (raw instanceof Map<?, ?> supplied && !supplied.isEmpty()) {
            return supplied;
        }
        String text = text(body.get("query"));
        if (text.isBlank()) {
            return Map.of("match_all", Map.of());
        }
        Map<String, Object> match = new LinkedHashMap<>();
        match.put("query", text);
        match.put("fields", FIELDS);
        match.put("lenient", true);
        return Map.of("multi_match", match);
    }

    /** A page between 1 and 1000 documents; 100 when the body names none. */
    private int size(Object value) {
        int size = number(value);
        if (size < 1) {
            throw new ApiException(400, "size has to be at least 1");
        }
        return Math.min(size, MAX_SIZE);
    }

    /** The keep-alive of the cursor: long enough to read the next page, short enough to expire. */
    private String ttl(Object value) {
        String ttl = text(value);
        if (ttl.isBlank()) {
            return "1m";
        }
        if (!TTL.matcher(ttl).matches()) {
            throw new ApiException(400, "ttl has to look like 30s, 1m or 1h - not \"" + ttl + "\"");
        }
        return ttl;
    }

    /** A page size, from a number or a numeric string, 100 when the body names none. */
    private static int number(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = text(value);
        if (text.isBlank()) {
            return 100;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException error) {
            throw new ApiException(400, "size has to be a number - not \"" + text + "\"");
        }
    }

    /** A body value as trimmed text, empty for anything that is not there. */
    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
