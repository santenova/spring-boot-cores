package com.tactical.core.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.service.FileIngestOptions;
import com.tactical.core.service.HttpIngestService;
import com.tactical.core.service.IngestLog;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Imports a file that already lives at a url, without uploading it first. With no flag the whole
 * import comes back as one JSON object; ?stream=true writes its phases as SSE frames instead, so a
 * large remote export is observable while it arrives.
 */
@RestController
@RequestMapping("/api/ingest")
public class HttpIngestController {

    private final HttpIngestService http;
    private final ObjectMapper mapper;
    private final IngestLog ingestLog;

    /** Wires the url importer, the JSON mapper the frames are written with, and the ingest log. */
    public HttpIngestController(HttpIngestService http, ObjectMapper mapper, IngestLog ingestLog) {
        this.http = http;
        this.mapper = mapper;
        this.ingestLog = ingestLog;
    }

    /**
     * The default: with no stream flag the whole import comes back as one JSON object, so a plain
     * curl call answers JSON a script can read.
     */
    @PostMapping(value = "/http", params = "!stream")
    public Map<String, Object> ingestDefault(@RequestBody(required = false) Map<String, Object> body,
                                             @RequestParam Map<String, String> query) {
        return ingest(body, query);
    }

    /**
     * The whole import as one JSON object: the answer /api/ingest/file gives, plus the url, the
     * remote filename, its content type and the number of bytes that were streamed. stream=false
     * is accepted as well, so a caller that still names the flag gets the same object.
     */
    @PostMapping(value = "/http", params = "stream=false")
    public Map<String, Object> ingest(@RequestBody(required = false) Map<String, Object> body,
                                      @RequestParam Map<String, String> query) {
        String url = value(body, query, "url");
        FileIngestOptions options = options(body, query);
        Map<String, Object> result = http.ingest(url, options, event -> { });
        ingestLog.imported("/api/ingest/http", "url", url, options, result);
        return result;
    }

    /**
     * The streaming interface, asked with stream=true: a fetch frame, then one download frame per
     * half megabyte, then a read frame, then a done frame carrying the import result. A failure is
     * sent as an error frame, because the 200 status is already on the wire once the stream starts.
     */
    @PostMapping(value = "/http", params = "stream=true", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> stream(@RequestBody(required = false) Map<String, Object> body,
                                                       @RequestParam Map<String, String> query) {
        String url = value(body, query, "url");
        FileIngestOptions options = options(body, query);
        StreamingResponseBody stream = outputStream -> {
            PrintWriter writer = new PrintWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8));
            try {
                Map<String, Object> result = http.ingest(url, options, event -> {
                    writer.print(frame(event));
                    writer.flush();
                });
                ingestLog.imported("/api/ingest/http", "url", url, options, result);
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
     * The shaping options, read from the JSON body and the query string, with the same defaults
     * an upload uses: index, mode, array, include, exclude, flatten, idField, idMode, mapping,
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

    /** One option: the JSON body's value first, then the query string, or null when neither has it. */
    private String value(Map<String, Object> body, Map<String, String> query, String key) {
        Object fromBody = body == null ? null : body.get(key);
        if (fromBody instanceof String text) {
            if (!text.isBlank()) {
                return text;
            }
        } else if (fromBody != null) {
            try {
                return mapper.writeValueAsString(fromBody);
            } catch (IOException error) {
                throw new ApiException(400, "The " + key + " value could not be read");
            }
        }
        String fromQuery = query.get(key);
        return fromQuery == null || fromQuery.isBlank() ? null : fromQuery;
    }

    /** A boolean option: the body or the query string, or the default when neither names it. */
    private boolean flag(Map<String, Object> body, Map<String, String> query, String key, boolean fallback) {
        String raw = value(body, query, key);
        return raw == null ? fallback : Boolean.parseBoolean(raw);
    }
}
