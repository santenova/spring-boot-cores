package com.tactical.core.web;

import com.tactical.core.service.PromptService;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Prompt templates as versioned documents: list them, read one with its whole history, create one
 * with its first version, append a version, read a version, point the prompt back at an older one,
 * edit its metadata and delete it.
 */
@RestController
@RequestMapping("/api/prompts")
public class PromptController {

    private final PromptService prompts;

    /** Wires the service the endpoints read and write through. */
    public PromptController(PromptService prompts) {
        this.prompts = prompts;
    }

    @GetMapping
    /** Every stored prompt, newest change first, with its version count and the active one. */
    public Map<String, Object> list() {
        return prompts.list();
    }

    @GetMapping("/{id}")
    /** One prompt with every revision it ever had, exactly as it was stored. */
    public Map<String, Object> get(@PathVariable String id) {
        return prompts.get(id);
    }

    @PostMapping
    /** Creates a prompt: name (or id), content for its first version, and optional metadata. */
    public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> body) {
        return prompts.create(body);
    }

    @PutMapping("/{id}")
    /** Edits the metadata of a prompt - name, description, category, tags - never its text. */
    public Map<String, Object> update(@PathVariable String id,
                                      @RequestBody(required = false) Map<String, Object> body) {
        return prompts.update(id, body);
    }

    @DeleteMapping("/{id}")
    /** Deletes a prompt and every revision it kept. */
    public Map<String, Object> delete(@PathVariable String id) {
        return prompts.delete(id);
    }

    @GetMapping("/{id}/versions")
    /** Every revision of one prompt, newest first, each with its text and its note. */
    public Map<String, Object> versions(@PathVariable String id) {
        return prompts.versions(id);
    }

    @PostMapping("/{id}/versions")
    /**
     * Appends a revision: content is required, note is optional, and activate false keeps the
     * prompt on the version it already had while the new text is stored beside it.
     */
    public Map<String, Object> addVersion(@PathVariable String id,
                                          @RequestBody(required = false) Map<String, Object> body) {
        return prompts.addVersion(id, body);
    }

    @GetMapping("/{id}/versions/{version}")
    /** One revision of one prompt, by its number. */
    public Map<String, Object> version(@PathVariable String id, @PathVariable int version) {
        return prompts.version(id, version);
    }

    @GetMapping("/{id}/active")
    /** The revision a caller uses when it names none: the active one, its text included. */
    public Map<String, Object> active(@PathVariable String id) {
        return prompts.active(id);
    }

    @PostMapping("/{id}/activate")
    /** Points the prompt back at a revision it already has, without writing to the history. */
    public Map<String, Object> activate(@PathVariable String id,
                                        @RequestBody(required = false) Map<String, Object> body) {
        return prompts.activate(id, body);
    }
}
