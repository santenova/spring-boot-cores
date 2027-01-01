package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.config.TacticalProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/**
 * A posted file becomes an index of its own: its records are shaped, their fields become a
 * mapping, the index is created and every record is bulk indexed. Each import is written to a
 * ledger as well, so what was imported, when and with which options stays auditable.
 */
@Service
public class FileIngestService {

    /** Every index this service creates starts here, apart from the cores and source indices. */
    public static final String INDEX_PREFIX = "knowledge_file_";
    /** A JSON set splits into one index per array, all under this prefix. */
    public static final String SET_PREFIX = "knowledge_set_";
    /** One record per import: the provenance trail. */
    public static final String IMPORT_INDEX = "knowledge_file_imports";

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final int SAMPLES = 3;
    private static final int FAILURES = 20;

    private final EsClient es;
    private final ObjectMapper mapper;
    private final FileRecords records;
    private final FileMapping mapping;
    private final EmbeddingService embeddings;
    private final int batchSize;
    private final int embedConcurrency;

    /** Wires the cluster client, the JSON mapper, the record helpers, the embedding model and the batch size. */
    public FileIngestService(EsClient es, ObjectMapper mapper, EmbeddingService embeddings,
                             TacticalProperties properties) {
        this.es = es;
        this.mapper = mapper;
        this.records = new FileRecords(mapper);
        this.mapping = new FileMapping(mapper);
        this.embeddings = embeddings;
        this.batchSize = Math.max(1, properties.ingest().batchSize());
        this.embedConcurrency = Math.max(1, properties.ingest().embedConcurrency());
    }

    /**
     * Imports a posted file. A JSON body carrying two or more top-level arrays of records and
     * naming none is a set: every array gets an index of its own, named
     * knowledge_set_&lt;stem&gt;_&lt;date&gt;_&lt;field&gt;, and the answer lists them. Everything
     * else is imported into a single index, exactly as before.
     */
    public Map<String, Object> ingestAll(String filename, String text, FileIngestOptions options) {
        if (text == null || text.isBlank()) {
            throw new ApiException(400, "The posted file is empty");
        }
        boolean named = options.array() != null && !options.array().isBlank();
        Map<String, JsonNode> arrays = named ? Map.of() : records.topLevelArrays(text);
        if (arrays.size() < 2) {
            return ingest(filename, text, options).asMap();
        }
        String importId = "imp_" + UUID.randomUUID().toString().substring(0, 8);
        List<String> log = new ArrayList<>();
        List<Map<String, Object>> indices = new ArrayList<>();
        int documents = 0;
        int indexed = 0;
        int failed = 0;
        for (String field : arrays.keySet()) {
            FileIngestOptions one = new FileIngestOptions(setIndexName(options.index(), filename, field, importId), "auto",
                    field, options.include(), options.exclude(), options.flatten(), options.idField(),
                    options.idMode(), options.mapping(), options.recreate(), options.append(), options.dryRun(),
                    options.vector(), options.source(), options.embed(), options.densevector());
            FileIngestResult result = ingest(filename, text, one);
            indices.add(result.asMap());
            documents += result.documents();
            indexed += result.indexed();
            failed += result.failed();
            log.add(result.index() + ": " + result.indexed() + " of " + result.documents() + " records");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("importId", importId);
        body.put("mode", "set");
        body.put("indices", indices);
        body.put("documents", documents);
        body.put("indexed", indexed);
        body.put("failed", failed);
        body.put("warnings", List.of(arrays.size() + " top-level arrays, one index each"));
        body.put("log", log);
        return body;
    }

    /**
     * Parses the file, shapes the records, infers the mapping, creates the index and imports
     * them. dryRun stops after the mapping, so a file can be inspected before anything is written.
     */
    public FileIngestResult ingest(String filename, String text, FileIngestOptions options) {
        if (text == null || text.isBlank()) {
            throw new ApiException(400, "The posted file is empty");
        }
        Instant started = Instant.now();
        String importId = "imp_" + UUID.randomUUID().toString().substring(0, 8);
        List<String> log = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        List<Map<String, Object>> docs = records.shaped(
                records.parse(filename, text, options.mode(), options.array(), warnings), options, warnings);
        if (docs.isEmpty()) {
            throw new ApiException(400, "No records found in " + (filename == null ? "the file" : filename));
        }
        String idField = options.idField() == null ? "" : options.idField().trim();
        if (!idField.isEmpty()) {
            long missing = docs.stream().filter(doc -> doc.get("_id") == null).count();
            if (missing > 0) {
                warnings.add(missing + " of " + docs.size() + " records carry no \"" + idField
                        + "\" and are indexed under a generated id");
            }
        }

        Map<String, Object> properties = mapping.properties(docs, warnings);
        Map<String, Object> overridden = mapping.overrideProperties(options.mapping(), warnings);
        // A dense vector per record is declared at the model's own width, before the caller's
        // mapping is applied, so an explicit definition of the field still wins
        if (options.embedding()) {
            properties.put(options.vectorField(), vectorMapping());
        }
        properties.putAll(overridden);
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("number_of_shards", 1);
        settings.put("number_of_replicas", 0);
        settings.putAll(mapping.overrideSettings(options.mapping()));

        String index = indexName(options.index(), filename, importId);
        log.add("Parsed " + docs.size() + " records into " + properties.size() + " fields");
        if (!overridden.isEmpty()) {
            log.add("Mapping overrides applied to " + String.join(", ", overridden.keySet()));
        }

        List<Map<String, Object>> samples = new ArrayList<>();
        for (int i = 0; i < Math.min(SAMPLES, docs.size()); i++) {
            // A copy, so a sample never grows a vector once the records are embedded
            samples.add(new LinkedHashMap<>(docs.get(i)));
        }

        if (options.dryRun()) {
            log.add("Dry run: " + index + " was not created and nothing was imported");
            if (options.embedding()) {
                log.add("Dry run: no record was embedded; " + options.vectorField() + " would be declared at "
                        + embeddings.dims() + "d");
            }
            return result(importId, index, filename, text, options, docs.size(), 0, 0,
                    properties, settings, samples, warnings, List.of(), started, log);
        }

        // The index is created, or its mapping extended, before a single record is written, so
        // the batch loop below always writes into an index that is already there
        createIndex(index, properties, settings, options.recreate(), options.append(), log);
        if (options.append()) {
            log.add("Appended to " + index + ": its documents are kept, " + properties.size()
                    + " fields ensured in its mapping");
        } else {
            log.add("Index " + index + " created" + (options.recreate() ? ", replacing any existing one" : ""));
        }
        List<Map<String, Object>> failures = new ArrayList<>();
        int documents = docs.size();
        int[] counts = writeBatches(index, docs, options, warnings, failures, log);
        log.add("Imported " + counts[0] + ", rejected " + counts[1]);
        FileIngestResult done = result(importId, index, filename, text, options, documents, counts[0], counts[1],
                properties, settings, samples, warnings, failures, started, log);
        recordImport(done.provenance(), log);
        return done;
    }

    /**
     * Imports every .json file of a directory in one run: each file goes through exactly the path a
     * posted file takes, the options decide where the records land, and append keeps the documents
     * the files before it wrote. The files are read in name order, so a run is repeatable, and one
     * file that cannot be read stops the run instead of leaving half a corpus behind silently.
     */
    public Map<String, Object> ingestDirectory(String directory, FileIngestOptions options) {
        if (directory == null || directory.isBlank()) {
            throw new ApiException(400, "A directory is required: the step imports the .json files it holds");
        }
        Path dir = Path.of(directory.trim());
        if (!Files.isDirectory(dir)) {
            throw new ApiException(400, "No directory at " + directory);
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> listing = Files.list(dir)) {
            listing.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted()
                    .forEach(files::add);
        } catch (IOException error) {
            throw new ApiException(400, "Could not read " + directory + ": " + error.getMessage());
        }
        if (files.isEmpty()) {
            throw new ApiException(409, "No .json files in " + directory);
        }
        List<Map<String, Object>> results = new ArrayList<>();
        String index = "";
        int documents = 0;
        int indexed = 0;
        int failed = 0;
        for (Path file : files) {
            String text;
            try {
                text = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException error) {
                throw new ApiException(400, "Could not read " + file + ": " + error.getMessage());
            }
            FileIngestResult result = ingest(file.getFileName().toString(), text, options);
            index = result.index();
            documents += result.documents();
            indexed += result.indexed();
            failed += result.failed();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("file", file.getFileName().toString());
            row.put("importId", result.importId());
            row.put("index", result.index());
            row.put("documents", result.documents());
            row.put("indexed", result.indexed());
            row.put("failed", result.failed());
            results.add(row);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("directory", directory);
        body.put("index", index);
        body.put("files", results.size());
        body.put("documents", documents);
        body.put("indexed", indexed);
        body.put("failed", failed);
        body.put("results", results);
        return body;
    }

    /** The most recent imports, newest first: what went in, with which options. */
    public List<Map<String, Object>> imports(int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("size", size);
        query.put("sort", List.of(Map.of("finished", Map.of("order", "desc"))));
        EsClient.EsResponse response = es.raw("POST", "/" + IMPORT_INDEX + "/_search", query);
        if (response.status() == 404) {
            return List.of();
        }
        JsonNode json = es.require(response, "Import ledger");
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode hit : json.path("hits").path("hits")) {
            out.add(asMap(hit.path("_source")));
        }
        return out;
    }

    /** The summary the caller sees and the ledger keeps: what, when, and with which options. */
    private FileIngestResult result(String importId, String index, String filename, String text,
                                    FileIngestOptions options, int documents, int indexed, int failed,
                                    Map<String, Object> properties, Map<String, Object> settings,
                                    List<Map<String, Object>> samples, List<String> warnings,
                                    List<Map<String, Object>> failures, Instant started, List<String> log) {
        Map<String, Object> provenance = new LinkedHashMap<>();
        provenance.put("import_id", importId);
        provenance.put("index", index);
        provenance.put("file", filename == null ? "" : filename);
        provenance.put("bytes", text.getBytes(StandardCharsets.UTF_8).length);
        provenance.put("mode", options.mode() == null || options.mode().isBlank() ? "auto" : options.mode());
        provenance.put("array", options.array() == null ? "" : options.array());
        provenance.put("include", options.include() == null ? "" : options.include());
        provenance.put("exclude", options.exclude() == null ? "" : options.exclude());
        provenance.put("flatten", options.flatten());
        provenance.put("id_field", options.idField() == null ? "" : options.idField());
        provenance.put("id_mode", options.idMode() == null || options.idMode().isBlank() ? "replace" : options.idMode());
        provenance.put("recreate", options.recreate());
        provenance.put("append", options.append());
        provenance.put("dry_run", options.dryRun());
        provenance.put("vector", options.vector() == null ? "" : options.vector());
        provenance.put("source", options.source() == null ? "" : options.source());
        provenance.put("embed", options.embed() == null ? "" : options.embed());
        provenance.put("densevector", options.vectorField());
        provenance.put("documents", documents);
        provenance.put("indexed", indexed);
        provenance.put("failed", failed);
        provenance.put("uploaded", started.toString());
        Instant finished = Instant.now();
        provenance.put("finished", finished.toString());
        provenance.put("duration_ms", Duration.between(started, finished).toMillis());
        return new FileIngestResult(importId, index, documents, indexed, failed, properties, settings,
                samples, warnings, failures, provenance, log);
    }

    /** Writes the import summary to the ledger; a ledger failure is logged, never fatal. */
    private void recordImport(Map<String, Object> provenance, List<String> log) {
        try {
            EsClient.EsResponse response = es.raw("PUT",
                    "/" + IMPORT_INDEX + "/_doc/" + provenance.get("import_id") + "?refresh=true", provenance);
            if (!response.ok()) {
                log.add("Import ledger write failed (HTTP " + response.status() + ")");
            }
        } catch (RuntimeException error) {
            log.add("Import ledger write failed: " + error.getMessage());
        }
    }

    /**
     * The index one array of a set goes to: knowledge_set_&lt;stem&gt;_&lt;stamp&gt;_&lt;field&gt;,
     * where the stamp belongs to this import, so two uploads never share an index.
     */
    private String setIndexName(String requested, String filename, String field, String importId) {
        String given = sanitize(requested);
        if (!given.isBlank()) {
            return indexName(given + "_" + field, filename, importId);
        }
        String name = filename == null ? "" : filename;
        int dot = name.lastIndexOf('.');
        String stem = sanitize(dot > 0 ? name.substring(0, dot) : name);
        return sanitize(SET_PREFIX + (stem.isBlank() ? "upload" : stem) + "_" + stamp(importId) + "_" + field);
    }

    /**
     * The name the index is created under: the one asked for, or the file stem with a stamp
     * unique to this import. An explicit index is honoured as given, so a caller who names an
     * index keeps writing to it; a generated one never collides with an earlier upload of the
     * same file, which is why every import answers with the index it actually used.
     */
    private String indexName(String requested, String filename, String importId) {
        String given = sanitize(requested);
        if (!given.isBlank()) {
            return given.startsWith("knowledge_") ? given : INDEX_PREFIX + given;
        }
        String stem = filename == null ? "" : filename.replaceAll("\\.[^.]+$", "");
        String base = sanitize(stem);
        return sanitize(INDEX_PREFIX + (base.isBlank() ? "upload" : base) + "_" + stamp(importId));
    }

    /**
     * One import's own stamp: the second it started, then its import id, so the index name is
     * unique per upload and traceable back to the ledger record that describes it.
     */
    private static String stamp(String importId) {
        String id = importId == null ? "" : importId.replace("imp_", "");
        return LocalDateTime.now().format(STAMP) + (id.isBlank() ? "" : "_" + id);
    }

    /** The dense_vector mapping every embedded record is stored under, at the model's own width. */
    private Map<String, Object> vectorMapping() {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "dense_vector");
        field.put("dims", embeddings.dims());
        field.put("index", true);
        field.put("similarity", "cosine");
        return field;
    }

    /**
     * Writes the records one batch at a time: the next batch is embedded, sent as a single bulk
     * request and then released, so the buffer never holds more than batchSize records and their
     * vectors however large the file is. batchSize is tactical.ingest.batch-size.
     */
    private int[] writeBatches(String index, List<Map<String, Object>> docs, FileIngestOptions options,
                               List<String> warnings, List<Map<String, Object>> failures, List<String> log) {
        int total = docs.size();
        int batches = (total + batchSize - 1) / batchSize;
        int batchNo = 0;
        int ok = 0;
        int failed = 0;
        int embedded = 0;
        int embedFailed = 0;
        while (!docs.isEmpty()) {
            batchNo++;
            long batchStart = System.currentTimeMillis();
            List<Map<String, Object>> batch = new ArrayList<>(docs.subList(0, Math.min(batchSize, docs.size())));
            docs.subList(0, batch.size()).clear();
            if (options.embedding()) {
                int[] vectors = embed(batch, options);
                embedded += vectors[0];
                embedFailed += vectors[1];
            }
            int[] counts = bulk(index, batch, options.idMode(), failures);
            ok += counts[0];
            failed += counts[1];
            log.add("Batch " + batchNo + "/" + batches + ": " + counts[0] + " indexed, " + counts[1]
                    + " rejected (" + (System.currentTimeMillis() - batchStart) + " ms)");
        }
        if (options.embedding()) {
            List<String> sources = options.sources();
            log.add("Embedded " + embedded + " of " + total + " records into " + options.vectorField() + " ("
                    + embeddings.dims() + "d) from " + (sources.isEmpty() ? "every field" : String.join(", ", sources)));
            if (embedFailed > 0) {
                warnings.add(embedFailed + " records could not be embedded and carry no vector");
            }
        }
        return new int[]{ok, failed};
    }

    /**
     * Embeds one batch from the text its source fields hold, into the record's vector field. A
     * record with no text is left without a vector rather than embedded empty, and a failure is
     * counted instead of aborting the import. Answers the number embedded and the number that
     * could not be.
     */
    private int[] embed(List<Map<String, Object>> docs, FileIngestOptions options) {
        List<String> sources = options.sources();
        // The text each record is embedded from, worked out once on this thread: the calls below
        // only carry it. A record with no text keeps no vector at all, as before.
        List<EmbedJob> jobs = new ArrayList<>();
        for (Map<String, Object> doc : docs) {
            String text = sourceText(doc, sources);
            if (!text.isBlank()) {
                jobs.add(new EmbedJob(doc, text));
            }
        }
        if (jobs.isEmpty()) {
            return new int[]{0, 0};
        }
        // One call per record, and each of those is a round trip: the batch is worth waiting for in
        // parallel. The lanes bound how much of the model host is used at once - a host with a card
        // takes more, a small one fewer - and every failure is counted rather than aborting the batch.
        AtomicInteger vectors = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        Semaphore lanes = new Semaphore(embedConcurrency);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (EmbedJob job : jobs) {
                executor.submit(() -> {
                    lanes.acquireUninterruptibly();
                    try {
                        job.doc().put(options.vectorField(), embeddings.embed(job.text()));
                        vectors.incrementAndGet();
                    } catch (RuntimeException error) {
                        failed.incrementAndGet();
                    } finally {
                        lanes.release();
                    }
                });
            }
        }
        return new int[]{vectors.get(), failed.get()};
    }

    /** One record waiting for its vector, and the text that vector is made from. */
    private record EmbedJob(Map<String, Object> doc, String text) {
    }

    /** The text one record is embedded from: its source fields, or the whole record when none is named. */
    private static String sourceText(Map<String, Object> doc, List<String> sources) {
        StringBuilder text = new StringBuilder();
        if (sources.isEmpty()) {
            for (Map.Entry<String, Object> field : doc.entrySet()) {
                if (!"_id".equals(field.getKey())) {
                    appendValue(text, field.getValue());
                }
            }
        } else {
            for (String field : sources) {
                appendValue(text, doc.get(field));
            }
        }
        return text.toString().trim();
    }

    /** Appends one value, joining a list with commas so tags read as text. */
    private static void appendValue(StringBuilder text, Object value) {
        if (value == null) {
            return;
        }
        if (!text.isEmpty()) {
            text.append(' ');
        }
        if (value instanceof Iterable<?> items) {
            StringBuilder joined = new StringBuilder();
            for (Object item : items) {
                if (item == null) {
                    continue;
                }
                if (!joined.isEmpty()) {
                    joined.append(", ");
                }
                joined.append(item);
            }
            text.append(joined);
        } else {
            text.append(value);
        }
    }

    /** Lowercase, no spaces, and nothing an index name may not start with. */
    public static String sanitize(String value) {
        if (value == null) {
            return "";
        }
        return value.toLowerCase(Locale.ROOT).trim()
                .replaceAll("[^a-z0-9_+-]+", "_")
                .replaceAll("^[_.+-]+", "");
    }

    /**
     * Creates the index with this mapping. With append on, an index that already exists is kept
     * and its mapping is only extended, which is what a second file for the same index needs;
     * otherwise recreate decides whether it is dropped first.
     */
    private void createIndex(String index, Map<String, Object> properties, Map<String, Object> settings,
                             boolean recreate, boolean append, List<String> log) {
        if (append && es.raw("HEAD", "/" + EsClient.enc(index), null).status() == 200) {
            // An existing mapping can be extended but never replaced, so only the fields the index
            // does not have yet are sent: a field the first file typed differently keeps the type
            // it already has, which a changed inference can never turn into a failed import
            Map<String, Object> existing = existingProperties(index);
            Map<String, Object> added = new LinkedHashMap<>();
            for (Map.Entry<String, Object> field : properties.entrySet()) {
                if (!existing.containsKey(field.getKey())) {
                    added.put(field.getKey(), field.getValue());
                }
            }
            if (added.isEmpty()) {
                log.add("Appended to " + index + ": every field is already mapped, so its mapping is unchanged");
                return;
            }
            EsClient.EsResponse merged = es.raw("PUT", "/" + EsClient.enc(index) + "/_mapping",
                    Map.of("properties", added));
            if (!merged.ok()) {
                throw new ApiException(merged.status(), "Could not extend the mapping of " + index + ": "
                        + EsClient.reason(merged.body()));
            }
            if (added.size() < properties.size()) {
                log.add("Mapping extended with " + added.size() + " new field(s); "
                        + (properties.size() - added.size()) + " keep the type " + index + " already had");
            }
            return;
        }
        // recreate=false on an index that is already there is refused before anything is written:
        // the answer says what to send instead of leaving Elasticsearch's own wording to be read,
        // and the status is the one a caller can act on without parsing a message
        if (!append && !recreate
                && es.raw("HEAD", "/" + EsClient.enc(index), null).status() == 200) {
            throw new ApiException(409, "Index " + index + " already exists - send recreate=true to replace it");
        }
        if (recreate && !append) {
            // A 404 means there was nothing to remove, which is the state asked for anyway
            es.raw("DELETE", "/" + EsClient.enc(index), null);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("settings", settings);
        body.put("mappings", Map.of("properties", properties));
        EsClient.EsResponse response = es.raw("PUT", "/" + EsClient.enc(index), body);
        if (response.ok()) {
            return;
        }
        String reason = EsClient.reason(response.body());
        if (reason.contains("already exists") || reason.contains("resource_already_exists")) {
            throw new ApiException(409, "Index " + index + " already exists - send recreate=true to replace it");
        }
        throw new ApiException(response.status(), "Could not create " + index + ": " + reason);
    }

    /**
     * The properties an index already has, so an append only adds the fields that are new. A
     * mapping that cannot be read counts as empty, which simply sends every field again.
     */
    private Map<String, Object> existingProperties(String index) {
        Map<String, Object> out = new LinkedHashMap<>();
        EsClient.EsResponse response = es.raw("GET", "/" + EsClient.enc(index) + "/_mapping", null);
        if (!response.ok() || response.body() == null) {
            return out;
        }
        for (JsonNode entry : response.body()) {
            JsonNode properties = entry.path("mappings").path("properties");
            properties.fieldNames().forEachRemaining(name -> out.put(name, properties.get(name)));
        }
        return out;
    }

    /**
     * Sends one batch as a single bulk request and answers how many documents were accepted and
     * how many the cluster rejected, keeping the first failures with the cluster's own reason.
     * One batch per call is what keeps the request payload, and the heap it needs, bounded.
     */
    private int[] bulk(String index, List<Map<String, Object>> batch, String idMode,
                       List<Map<String, Object>> failures) {
        boolean createOnly = "create".equalsIgnoreCase(idMode == null ? "" : idMode.trim());
        StringBuilder payload = new StringBuilder();
        for (Map<String, Object> doc : batch) {
            Map<String, Object> body = new LinkedHashMap<>(doc);
            Object id = body.remove("_id");
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("_index", index);
            if (id != null) {
                meta.put("_id", String.valueOf(id));
            }
            String action = createOnly && id != null ? "create" : "index";
            try {
                payload.append(mapper.writeValueAsString(Map.of(action, meta))).append('\n')
                        .append(mapper.writeValueAsString(body)).append('\n');
            } catch (IOException error) {
                throw new ApiException(500, "Could not serialise a bulk request");
            }
        }
        JsonNode json = es.require(es.ndjson("/_bulk?refresh=true", payload.toString()), "Bulk index");
        int ok = 0;
        int failed = 0;
        for (JsonNode item : json.path("items")) {
            JsonNode outcome = item.has("create") ? item.path("create") : item.path("index");
            int status = outcome.path("status").asInt(0);
            if (status >= 200 && status < 300) {
                ok++;
            } else {
                failed++;
                if (failures.size() < FAILURES) {
                    Map<String, Object> failure = new LinkedHashMap<>();
                    failure.put("id", outcome.path("_id").asText(""));
                    failure.put("status", status);
                    failure.put("reason", outcome.path("error").path("reason").asText("rejected"));
                    failures.add(failure);
                }
            }
        }
        return new int[]{ok, failed};
    }

    /** One JSON object node as a mutable map, which is what the bulk import posts. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(JsonNode node) {
        return mapper.convertValue(node, Map.class);
    }
}
