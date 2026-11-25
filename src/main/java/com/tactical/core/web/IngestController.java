package com.tactical.core.web;

import com.tactical.core.api.Dtos.IngestRequest;
import com.tactical.core.api.Dtos.IngestResult;
import com.tactical.core.service.IngestLog;
import com.tactical.core.service.IngestService;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingest")
public class IngestController {

    private final IngestService ingest;
    private final IngestLog ingestLog;

    /** Wires the ingestion service and the log every successful ingest is written to. */
    public IngestController(IngestService ingest, IngestLog ingestLog) {
        this.ingest = ingest;
        this.ingestLog = ingestLog;
    }

    @PostMapping
    /** Builds one core from the given topics and returns the ingestion log. */
    public IngestResult run(@RequestBody IngestRequest request) {
        IngestResult result = ingest.run(request);
        Map<String, Object> created = IngestLog.created(result);
        created.put("steps", result.log().size());
        ingestLog.success("/api/ingest", IngestLog.parameters(request), created);
        return result;
    }
}
