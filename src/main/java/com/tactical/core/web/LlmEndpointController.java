package com.tactical.core.web;

import com.tactical.core.service.LlmEndpoints;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The LLM endpoint index: every OpenAI-compatible host the service can talk to, which one is
 * active, and the calls that change it. A token is never returned - only whether one is set.
 */
@RestController
@RequestMapping("/api/llm/endpoints")
public class LlmEndpointController {

    private final LlmEndpoints endpoints;

    /** Wires the endpoint index the model client reads on every call. */
    public LlmEndpointController(LlmEndpoints endpoints) {
        this.endpoints = endpoints;
    }

    /** Every endpoint in the index, the active one flagged, and the count beside it. */
    @GetMapping
    public Map<String, Object> list() {
        List<Map<String, Object>> rows = endpoints.list();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("active", endpoints.activeId());
        body.put("endpoints", rows);
        body.put("count", rows.size());
        return body;
    }

    /** Define or replace one endpoint: id (or label), baseUrl, chatModel, embeddingModel, apiKey. */
    @PostMapping
    public Map<String, Object> define(@RequestBody Map<String, Object> body) {
        return endpoints.define(body);
    }

    /** Make one endpoint the host every model call goes to. */
    @PostMapping("/{id}/activate")
    public Map<String, Object> activate(@PathVariable("id") String id) {
        return endpoints.activate(id);
    }

    /** Remove one endpoint; the last one stays, because a model call needs a host. */
    @DeleteMapping("/{id}")
    public Map<String, Object> remove(@PathVariable("id") String id) {
        return endpoints.remove(id);
    }
}
