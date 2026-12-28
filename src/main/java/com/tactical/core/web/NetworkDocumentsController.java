package com.tactical.core.web;

import com.tactical.core.service.NetworkDocuments;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The network's results as documents: every finished turn is filed when it closes, and these three
 * endpoints read them back - the list, one document, and the file itself. The file is served with
 * Content-Disposition, so a browser saves it instead of rendering it.
 */
@RestController
@RequestMapping("/api/network/documents")
public class NetworkDocumentsController {

    private final NetworkDocuments documents;

    /** Wires the documents the network files. */
    public NetworkDocumentsController(NetworkDocuments documents) {
        this.documents = documents;
    }

    /**
     * Every turn filed as a document, newest first, each with the address of its markdown file.
     * conversation and promptFingerprint narrow the list; limit caps it at 500.
     */
    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String conversation,
                                    @RequestParam(required = false) String promptFingerprint,
                                    @RequestParam(required = false) Integer limit) {
        return documents.list(conversation, promptFingerprint, limit);
    }

    /** One document: the prompt, the answer, the plan, the handoffs and the projects of one turn. */
    @GetMapping("/{id}")
    public Map<String, Object> one(@PathVariable String id) {
        return documents.get(id);
    }

    /**
     * The document as a file: format=md (default) is the markdown it was filed as, format=json the
     * whole turn with its segments, format=txt the same content without the markup.
     */
    @GetMapping("/{id}/download")
    public ResponseEntity<String> download(@PathVariable String id,
                                           @RequestParam(defaultValue = "md") String format) {
        NetworkDocuments.File file = documents.download(id, format);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + file.filename() + "\"")
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.body());
    }
}
