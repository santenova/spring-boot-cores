package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.SampleImportRequest;
import com.tactical.core.api.Dtos.SampleImportResult;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

/**
 * The sample documents the project ships, bulk loaded into a searchable source index. Core
 * ingestion reads every index except the app's own, so after this call /api/ingest has
 * something to widen a query over on a fresh cluster.
 */
@Service
public class SampleService {

    /** The shipped file; pom.xml maps sample-data onto the classpath under this name. */
    private static final String SAMPLE_FILE = "sample-data/documents.ndjson";
    private static final String DEFAULT_INDEX = "knowledge_source_samples";
    /** The quote corpus: one row of quote, author and tags per document. */
    private static final String QUOTES_FILE = "sample-data/quotes.csv";
    private static final String QUOTES_INDEX = "knowledge_source_quotes";

    private final EsClient es;
    private final ObjectMapper mapper;

    /** Wires the cluster and the JSON mapper used for the bulk actions. */
    public SampleService(EsClient es, ObjectMapper mapper) {
        this.es = es;
        this.mapper = mapper;
    }

    /**
     * Creates the source index when it is missing, then indexes every sample document under a
     * stable id, so running this twice updates the same documents instead of duplicating them.
     */
    public SampleImportResult importSamples(SampleImportRequest request) {
        return bulkIndex(indexOf(request, DEFAULT_INDEX), "sample", readLines(SAMPLE_FILE), SAMPLE_FILE);
    }

    /** The quote corpus: one document per row, the author as its title and the row's tags as tags. */
    public SampleImportResult importQuotes(SampleImportRequest request) {
        return bulkIndex(indexOf(request, QUOTES_INDEX), "quote", readQuoteLines(), QUOTES_FILE);
    }

    /** The index the caller named, or the default one when the body named none. */
    private String indexOf(SampleImportRequest request, String fallback) {
        return request == null || request.index() == null || request.index().isBlank()
                ? fallback
                : request.index().trim();
    }

    /** Bulk indexes one line per document under a stable id, so a second run updates in place. */
    private SampleImportResult bulkIndex(String index, String idPrefix, List<String> lines, String file) {
        if (lines.isEmpty()) {
            throw new ApiException(500, file + " holds no documents");
        }
        List<String> log = new ArrayList<>();
        ensureIndex(index, log);

        StringBuilder bulk = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("_index", index);
            meta.put("_id", idPrefix + "-" + (i + 1));
            bulk.append(write(Map.of("index", meta))).append('\n').append(lines.get(i)).append('\n');
        }
        EsClient.EsResponse response = es.ndjson("/_bulk", bulk.toString());
        if (!response.ok()) {
            throw new ApiException(response.status(), "Bulk import failed: " + EsClient.reason(response.body()));
        }

        int indexed = 0;
        int failed = 0;
        String firstReason = "";
        JsonNode items = response.body() == null ? null : response.body().path("items");
        if (items != null && items.isArray()) {
            for (JsonNode item : items) {
                JsonNode result = item.path("index");
                int status = result.path("status").asInt(0);
                if (status >= 200 && status < 300) {
                    indexed++;
                } else {
                    failed++;
                    if (firstReason.isEmpty()) {
                        firstReason = result.path("error").path("reason").asText(
                                result.path("error").path("type").asText("unknown"));
                    }
                }
            }
        }
        if (failed > 0) {
            log.add(failed + " documents rejected: " + firstReason);
        }
        log.add("Source index: " + index);
        return new SampleImportResult(index, lines.size(), indexed, failed, log);
    }

    /** A source index only needs the text fields the wide net reads; tags stay keyword. */
    private void ensureIndex(String index, List<String> log) {
        EsClient.EsResponse existing = es.raw("GET", "/" + EsClient.enc(index), null);
        if (existing.status() == 200) {
            log.add("Index already exists: " + index);
            return;
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("title", Map.of("type", "text"));
        properties.put("snippet", Map.of("type", "text"));
        properties.put("content", Map.of("type", "text"));
        properties.put("url", Map.of("type", "keyword"));
        properties.put("tags", Map.of("type", "keyword"));
        Map<String, Object> body = Map.of("mappings", Map.of("properties", properties));
        EsClient.EsResponse created = es.raw("PUT", "/" + EsClient.enc(index), body);
        // 400 means a concurrent call created it first, which is not a failure here
        if (created.status() >= 300 && created.status() != 400) {
            throw new ApiException(created.status(),
                    "Could not create " + index + ": " + EsClient.reason(created.body()));
        }
        log.add("Created source index: " + index);
    }

    /** A shipped NDJSON file, one validated JSON document per line. */
    private List<String> readLines(String file) {
        List<String> lines = new ArrayList<>();
        for (String line : readResource(file).split("\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            // A malformed line is caught here rather than rejected by the cluster mid-bulk
            try {
                mapper.readTree(trimmed);
            } catch (IOException error) {
                throw new ApiException(500, file + " holds a line that is not JSON: " + error.getMessage());
            }
            lines.add(trimmed);
        }
        return lines;
    }

    /** The quote CSV as NDJSON: the quote as snippet and content, the author as title. */
    private List<String> readQuoteLines() {
        List<String> lines = new ArrayList<>();
        boolean first = true;
        for (List<String> row : parseCsv(readResource(QUOTES_FILE))) {
            if (row.size() < 2) {
                continue;
            }
            // The dataset ships a header row; it is only skipped when it really is one
            if (first) {
                first = false;
                if ("quote".equalsIgnoreCase(row.get(0).trim())) {
                    continue;
                }
            }
            String quote = row.get(0).trim();
            if (quote.isEmpty()) {
                continue;
            }
            List<String> tags = new ArrayList<>();
            if (row.size() > 2) {
                for (String tag : row.get(2).split(",")) {
                    if (!tag.isBlank()) {
                        tags.add(tag.trim());
                    }
                }
            }
            String author = row.get(1).trim();
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("title", author.isEmpty() ? "Unsourced quote" : author);
            doc.put("snippet", quote.length() > 300 ? quote.substring(0, 300) : quote);
            doc.put("content", quote);
            doc.put("tags", tags);
            lines.add(write(doc));
        }
        return lines;
    }

    /**
     * A whole CSV file as rows of cells. A quoted cell may hold commas, escaped quotes and line
     * breaks, so the text is walked character by character instead of split on newlines.
     */
    private List<List<String>> parseCsv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else if (c != '\r') {
                cell.append(c);
            }
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    /** A classpath resource as text; pom.xml maps sample-data onto the classpath. */
    private String readResource(String file) {
        ClassPathResource resource = new ClassPathResource(file);
        if (!resource.exists()) {
            throw new ApiException(500, "No " + file + " on the classpath");
        }
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new ApiException(500, "Could not read " + file + ": " + error.getMessage());
        }
    }

    /** One bulk action as JSON; a value that cannot be written is a 500 with the reason. */
    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (IOException error) {
            throw new ApiException(500, "Could not serialise the bulk action: " + error.getMessage());
        }
    }
}
