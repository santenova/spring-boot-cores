package com.tactical.core.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What one file produced: where it went, how much of it landed, what was rejected and how the
 * import can be reproduced. The same summary is returned to the caller and kept in the ledger.
 */
public record FileIngestResult(String importId, String index, int documents, int indexed, int failed,
                               Map<String, Object> mapping, Map<String, Object> settings,
                               List<Map<String, Object>> samples, List<String> warnings,
                               List<Map<String, Object>> failures, Map<String, Object> provenance,
                               List<String> log) {

    /** The JSON body the endpoint returns. */
    public Map<String, Object> asMap() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("importId", importId);
        body.put("index", index);
        body.put("documents", documents);
        body.put("indexed", indexed);
        body.put("failed", failed);
        body.put("mapping", mapping);
        body.put("settings", settings);
        body.put("samples", samples);
        body.put("warnings", warnings);
        body.put("failures", failures);
        body.put("provenance", provenance);
        body.put("log", log);
        return body;
    }
}
