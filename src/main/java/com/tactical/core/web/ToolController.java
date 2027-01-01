package com.tactical.core.web;

import com.tactical.core.service.ToolRegistry;
import com.tactical.core.service.ToolRegistry.RunRequest;
import com.tactical.core.service.ToolRegistry.Tool;
import com.tactical.core.service.ToolRegistry.ToolRequest;
import jakarta.servlet.http.HttpServletRequest;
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
 * The custom tool registry: the tools the API can call, and the endpoint that runs one. The first
 * tool is the generic curl request, which makes any address reachable in one call. Behind it sit the
 * four the stack ships with: the service's own health, its recent telemetry, the schema-aware
 * Elasticsearch CLI through its HTTP wrapper, and web search.
 */
@RestController
@RequestMapping("/api/tools")
public class ToolController {

    private final ToolRegistry tools;

    /** Wires the registry. */
    public ToolController(ToolRegistry tools) {
        this.tools = tools;
    }

    /** GET /api/tools - every tool, the seeded curl request first. */
    @GetMapping
    public Map<String, Object> list() {
        List<Tool> all = tools.list();
        return Map.of("count", all.size(), "tools", all);
    }

    /** GET /api/tools/{id} - one tool, 404 when nothing is stored under that id. */
    @GetMapping("/{id}")
    public Tool get(@PathVariable String id) {
        return tools.get(id);
    }

    /** POST /api/tools - define or replace one tool; its id is the slug of its name. */
    @PostMapping
    public Tool create(@RequestBody ToolRequest request) {
        return tools.save(request);
    }

    /** DELETE /api/tools/{id} - remove one tool; the seeded curl request stays. */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        tools.delete(id);
        return Map.of("id", id, "deleted", true);
    }

    /** POST /api/tools/{id}/run - make the request and answer with what came back. */
    @PostMapping("/{id}/run")
    public Map<String, Object> run(@PathVariable String id,
                                   @RequestBody(required = false) RunRequest request,
                                   HttpServletRequest http) {
        return tools.run(id, request == null ? null : request.args(), credentials(http));
    }

    /**
     * The caller's own credentials, carried into the tool's request: the session cookie or the
     * bearer key it presented. The seeded operational tools ask this service itself, so forwarding
     * them is what lets a run pass the same check the caller did, instead of opening a path up.
     */
    private static Map<String, String> credentials(HttpServletRequest http) {
        Map<String, String> forward = new LinkedHashMap<>();
        String authorization = http.getHeader("Authorization");
        if (authorization != null && !authorization.isBlank()) {
            forward.put("Authorization", authorization);
        }
        String cookie = http.getHeader("Cookie");
        if (cookie != null && !cookie.isBlank()) {
            forward.put("Cookie", cookie);
        }
        return forward;
    }
}
