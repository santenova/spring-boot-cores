package com.tactical.core.web;

import com.tactical.core.api.Dtos.SampleImportRequest;
import com.tactical.core.api.Dtos.SampleImportResult;
import com.tactical.core.service.SampleService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Loads the shipped sample files - source documents and the quote corpus - into source indexes. */
@RestController
@RequestMapping("/api/samples")
public class SampleController {

    private final SampleService samples;

    /** Wires the sample importer. */
    public SampleController(SampleService samples) {
        this.samples = samples;
    }

    /** POST /api/samples/import - an empty body uses knowledge_source_samples. */
    @PostMapping("/import")
    public SampleImportResult importSamples(@RequestBody(required = false) SampleImportRequest request) {
        return samples.importSamples(request);
    }

    /** POST /api/samples/import-quotes - an empty body uses knowledge_source_quotes. */
    @PostMapping("/import-quotes")
    public SampleImportResult importQuotes(@RequestBody(required = false) SampleImportRequest request) {
        return samples.importQuotes(request);
    }
}
