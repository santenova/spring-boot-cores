package com.tactical.core.web;

import com.tactical.core.service.FileIngestOptions;
import com.tactical.core.service.FileIngestService;
import com.tactical.core.service.IngestLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Posts a file and gets an index back: the mapping is generated from the file's own fields. */
@RestController
@RequestMapping("/api/ingest")
public class FileIngestController {

    private final FileIngestService files;
    private final IngestLog ingestLog;

    /** Wires the file ingest service and the log every successful import is written to. */
    public FileIngestController(FileIngestService files, IngestLog ingestLog) {
        this.files = files;
        this.ingestLog = ingestLog;
    }

    /**
     * Multipart upload: the file itself plus the shaping options - index, mode (auto, blocks,
     * lines, file), array, include, exclude, flatten, idField, idMode, mapping, recreate, append,
     * dryRun, vector (embed stores a dense vector per record) and source (the fields that vector is
     * built from), or the shorter embed (the fields to embed) with densevector (the field the
     * vector is stored in, embedding by default). append=true adds the records to an index that already exists and keeps its
     * documents, extending its mapping with any new field, so several files can build one index.
     * A JSON body with several top-level arrays and no array named becomes one index per array.
     */
    @PostMapping(value = "/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file,
                                      @RequestParam(value = "index", required = false) String index,
                                      @RequestParam(value = "mode", required = false, defaultValue = "auto") String mode,
                                      @RequestParam(value = "array", required = false) String array,
                                      @RequestParam(value = "include", required = false) String include,
                                      @RequestParam(value = "exclude", required = false) String exclude,
                                      @RequestParam(value = "flatten", required = false, defaultValue = "false") boolean flatten,
                                      @RequestParam(value = "idField", required = false) String idField,
                                      @RequestParam(value = "idMode", required = false, defaultValue = "replace") String idMode,
                                      @RequestParam(value = "mapping", required = false) String mapping,
                                      @RequestParam(value = "recreate", required = false, defaultValue = "true") boolean recreate,
                                      @RequestParam(value = "append", required = false, defaultValue = "false") boolean append,
                                      @RequestParam(value = "dryRun", required = false, defaultValue = "false") boolean dryRun,
                                      @RequestParam(value = "vector", required = false) String vector,
                                      @RequestParam(value = "source", required = false) String source,
                                      @RequestParam(value = "embed", required = false) String embed,
                                      @RequestParam(value = "densevector", required = false) String densevector)
            throws IOException {
        String text = new String(file.getBytes(), StandardCharsets.UTF_8);
        FileIngestOptions options = new FileIngestOptions(index, mode, array, include, exclude, flatten,
                idField, idMode, mapping, recreate, append, dryRun, vector, source, embed, densevector);
        Map<String, Object> result = files.ingestAll(file.getOriginalFilename(), text, options);
        ingestLog.imported("/api/ingest/file", "file", file.getOriginalFilename(), options, result);
        return result;
    }

    /**
     * The same ingest from a piped body: the name parameter stands in for the filename. Any
     * content type is accepted, because a body is text whatever label it carries - text/plain,
     * text/csv, application/json and application/x-ndjson all arrive here. A multipart request
     * is claimed by the mapping above, which matches its type exactly.
     */
    @PostMapping(value = "/file", consumes = MediaType.ALL_VALUE)
    public Map<String, Object> uploadText(@RequestBody String text,
                                          @RequestParam(value = "name", required = false) String name,
                                          @RequestParam(value = "index", required = false) String index,
                                          @RequestParam(value = "mode", required = false, defaultValue = "auto") String mode,
                                          @RequestParam(value = "array", required = false) String array,
                                          @RequestParam(value = "include", required = false) String include,
                                          @RequestParam(value = "exclude", required = false) String exclude,
                                          @RequestParam(value = "flatten", required = false, defaultValue = "false") boolean flatten,
                                          @RequestParam(value = "idField", required = false) String idField,
                                          @RequestParam(value = "idMode", required = false, defaultValue = "replace") String idMode,
                                          @RequestParam(value = "mapping", required = false) String mapping,
                                          @RequestParam(value = "recreate", required = false, defaultValue = "true") boolean recreate,
                                      @RequestParam(value = "append", required = false, defaultValue = "false") boolean append,
                                          @RequestParam(value = "dryRun", required = false, defaultValue = "false") boolean dryRun,
                                          @RequestParam(value = "vector", required = false) String vector,
                                          @RequestParam(value = "source", required = false) String source,
                                          @RequestParam(value = "embed", required = false) String embed,
                                          @RequestParam(value = "densevector", required = false) String densevector) {
        FileIngestOptions options = new FileIngestOptions(index, mode, array, include, exclude, flatten,
                idField, idMode, mapping, recreate, append, dryRun, vector, source, embed, densevector);
        Map<String, Object> result = files.ingestAll(name, text, options);
        ingestLog.imported("/api/ingest/file", "file", name, options, result);
        return result;
    }

    /** The import ledger: what was ingested, when, and with which options. */
    @GetMapping("/imports")
    public Map<String, Object> imports(@RequestParam(value = "limit", required = false, defaultValue = "20") int limit) {
        List<Map<String, Object>> imports = files.imports(limit);
        return Map.of("imports", imports, "count", imports.size());
    }
}
