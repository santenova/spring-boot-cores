package com.tactical.core.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.service.FileIngestOptions;
import com.tactical.core.service.S3IngestService;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Imports objects out of an S3-compatible bucket, one tenant at a time. A profile names a tenant
 * and its bucket; the tenant's micro id is part of every index the import writes. Profiles are
 * listed, defined and removed here too, and one of them is always the default.
 */
@RestController
@RequestMapping("/api/ingest/s3")
public class S3IngestController {

    private final S3IngestService s3;
    private final ObjectMapper mapper;

    /** Wires the S3 importer and the JSON mapper the stream frames are written with. */
    public S3IngestController(S3IngestService s3, ObjectMapper mapper) {
        this.s3 = s3;
        this.mapper = mapper;
    }

    /** Every configured profile, the default one flagged, credentials left out. */
    @GetMapping("/profiles")
    public Map<String, Object> profiles() {
        List<Map<String, Object>> profiles = s3.profiles();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("default", s3.defaultId());
        body.put("profiles", profiles);
        body.put("count", profiles.size());
        return body;
    }

    /** Define or replace one profile: id, tenant, endpoint, bucket, and its credentials. */
    @PostMapping("/profiles")
    public Map<String, Object> define(@RequestBody Map<String, Object> body) {
        return s3.define(body);
    }

    /** Remove one profile by id; the last one stays, because a request needs a default. */
    @DeleteMapping("/profiles/{id}")
    public Map<String, Object> remove(@PathVariable("id") String id) {
        return Map.of("removed", s3.remove(id));
    }

    /**
     * The default: with no stream flag the whole import comes back as one JSON object, so a plain
     * curl call answers JSON a script can read.
     */
    @PostMapping(params = "!stream")
    public Map<String, Object> ingestDefault(@RequestBody(required = false) Map<String, Object> body,
                                             @RequestParam Map<String, String> query) {
        return ingest(body, query);
    }

    /**
     * The whole import as one JSON object: the profile, the tenant, the objects, the indices they
     * became and the counts. keys names objects exactly; without it everything under prefix is
     * imported, up to limit. Every file ingest option applies to each object. stream=false is
     * accepted as well, so a caller that still names the flag gets the same object.
     */
    @PostMapping(params = "stream=false")
    public Map<String, Object> ingest(@RequestBody(required = false) Map<String, Object> body,
                                      @RequestParam Map<String, String> query) {
        return s3.ingest(value(body, query, "profile"), value(body, query, "prefix"), keys(body, query),
                number(body, query, "limit"), options(body, query), event -> { });
    }

    /**
     * The streaming interface, asked with stream=true: a profile frame, then one fetch and one
     * indexed frame per object, then a done frame carrying the totals. A failed object is reported
     * as an error frame and the batch carries on, because one unreadable file should not stop the
     * others.
     */
    @PostMapping(params = "stream=true", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> stream(@RequestBody(required = false) Map<String, Object> body,
                                                       @RequestParam Map<String, String> query) {
        String profile = value(body, query, "profile");
        String prefix = value(body, query, "prefix");
        List<String> keys = keys(body, query);
        int limit = number(body, query, "limit");
        FileIngestOptions options = options(body, query);
        StreamingResponseBody stream = outputStream -> {
            PrintWriter writer = new PrintWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8));
            try {
                Map<String, Object> result = s3.ingest(profile, prefix, keys, limit, options, event -> {
                    writer.print(frame(event));
                    writer.flush();
                });
                Map<String, Object> done = new LinkedHashMap<>();
                done.put("done", true);
                done.putAll(result);
                writer.print(frame(done));
                writer.flush();
            } catch (RuntimeException error) {
                Map<String, Object> failed = new LinkedHashMap<>();
                failed.put("phase", "error");
                failed.put("error", String.valueOf(error.getMessage()));
                writer.print(frame(failed));
                writer.flush();
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header("Cache-Control", "no-cache")
                .body(stream);
    }

    /** Wraps one payload as a single SSE data frame. */
    private String frame(Map<String, Object> payload) {
        try {
            return "data: " + mapper.writeValueAsString(payload) + "\n\n";
        } catch (IOException error) {
            return "data: {\"error\":\"serialisation failed\"}\n\n";
        }
    }

    /**
     * The shaping options, read from the JSON body and the query string with the same defaults an
     * upload uses: index, mode, array, include, exclude, flatten, idField, idMode, mapping,
     * recreate, append, dryRun, vector, source, embed and densevector.
     */
    private FileIngestOptions options(Map<String, Object> body, Map<String, String> query) {
        String mode = value(body, query, "mode");
        String idMode = value(body, query, "idMode");
        return new FileIngestOptions(
                value(body, query, "index"),
                mode == null ? "auto" : mode,
                value(body, query, "array"),
                value(body, query, "include"),
                value(body, query, "exclude"),
                flag(body, query, "flatten", false),
                value(body, query, "idField"),
                idMode == null ? "replace" : idMode,
                value(body, query, "mapping"),
                flag(body, query, "recreate", true),
                flag(body, query, "append", false),
                flag(body, query, "dryRun", false),
                value(body, query, "vector"),
                value(body, query, "source"),
                value(body, query, "embed"),
                value(body, query, "densevector"));
    }

    /** The objects to import: a keys array in the body, or a comma-separated keys parameter. */
    private List<String> keys(Map<String, Object> body, Map<String, String> query) {
        List<String> out = new ArrayList<>();
        Object fromBody = body == null ? null : body.get("keys");
        if (fromBody instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
        } else if (fromBody instanceof String text && !text.isBlank()) {
            for (String part : text.split(",")) {
                if (!part.isBlank()) {
                    out.add(part.trim());
                }
            }
        }
        String raw = query.get("keys");
        if (raw != null && !raw.isBlank()) {
            for (String part : raw.split(",")) {
                if (!part.isBlank()) {
                    out.add(part.trim());
                }
            }
        }
        return out;
    }

    /** One option: the JSON body's value first, then the query string, or null when neither has it. */
    private String value(Map<String, Object> body, Map<String, String> query, String key) {
        Object fromBody = body == null ? null : body.get(key);
        if (fromBody instanceof String text) {
            if (!text.isBlank()) {
                return text;
            }
        } else if (fromBody != null) {
            return String.valueOf(fromBody);
        }
        String fromQuery = query.get(key);
        return fromQuery == null || fromQuery.isBlank() ? null : fromQuery;
    }

    /** A boolean option: the body or the query string, or the default when neither names it. */
    private boolean flag(Map<String, Object> body, Map<String, String> query, String key, boolean fallback) {
        String raw = value(body, query, key);
        return raw == null ? fallback : Boolean.parseBoolean(raw);
    }

    /** A whole-number option, 0 when it is missing so the service can apply its own ceiling. */
    private int number(Map<String, Object> body, Map<String, String> query, String key) {
        String raw = value(body, query, key);
        if (raw == null) {
            return 0;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException error) {
            throw new ApiException(400, "The " + key + " value must be a whole number");
        }
    }
}
