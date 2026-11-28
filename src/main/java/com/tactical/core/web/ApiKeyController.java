package com.tactical.core.web;

import com.tactical.core.service.ApiKeyService;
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
 * The API keys: who may call the service, how often, and what each key has spent. A key's secret
 * is returned once, when it is created, and only its first characters are listed afterwards.
 */
@RestController
@RequestMapping("/api/keys")
public class ApiKeyController {

    private final ApiKeyService keys;

    /** Wires the key index. */
    public ApiKeyController(ApiKeyService keys) {
        this.keys = keys;
    }

    /** GET /api/keys - every key with its rate and its counters, and whether a key is required. */
    @GetMapping
    public Map<String, Object> list() {
        List<Map<String, Object>> rows = keys.list();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("required", keys.required());
        body.put("header", keys.headerName());
        body.put("count", rows.size());
        body.put("keys", rows);
        return body;
    }

    /** POST /api/keys - name and an optional perMinute; the answer carries the secret once. */
    @PostMapping
    public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> body) {
        return keys.create(body);
    }

    /** DELETE /api/keys/{id} - removes one key and reports how many are left. */
    @DeleteMapping("/{id}")
    public Map<String, Object> remove(@PathVariable("id") String id) {
        return keys.remove(id);
    }
}
