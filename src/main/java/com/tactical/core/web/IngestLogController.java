package com.tactical.core.web;

import com.tactical.core.service.IngestLog;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Reads back the ingest log: one entry per successful ingest under /api/ingest/*. */
@RestController
@RequestMapping("/api/ingest")
public class IngestLogController {

    private final IngestLog ingestLog;

    /** Wires the ingest log. */
    public IngestLogController(IngestLog ingestLog) {
        this.ingestLog = ingestLog;
    }

    /** The log, newest first: the endpoint, the parameters it was given and what it created. */
    @GetMapping("/log")
    public Map<String, Object> log(@RequestParam(value = "limit", required = false, defaultValue = "20") int limit) {
        List<Map<String, Object>> entries = ingestLog.recent(limit);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("index", IngestLog.INDEX);
        body.put("count", entries.size());
        body.put("log", entries);
        return body;
    }
}
