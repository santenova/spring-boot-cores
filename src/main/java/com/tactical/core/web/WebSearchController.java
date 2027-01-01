package com.tactical.core.web;

import com.tactical.core.service.WebSearchService;
import com.tactical.core.service.WebSearchService.Answer;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Web search, and the providers behind it. The seeded websearch tool of the registry calls the same
 * endpoint, so a persona network step reaches the web without a tool of its own being defined.
 */
@RestController
@RequestMapping("/api/websearch")
public class WebSearchController {

    private final WebSearchService service;

    public WebSearchController(WebSearchService service) {
        this.service = service;
    }

    /** GET /api/websearch/providers - the providers, the default, and whether ollama.com has a key. */
    @GetMapping("/providers")
    public Map<String, Object> providers() {
        return service.providers();
    }

    /**
     * POST /api/websearch - {"query":"...","provider":"auto","limit":5}. provider and limit may also
     * arrive as query parameters, which is how the registry's websearch tool passes them.
     */
    @PostMapping
    public Answer search(@RequestBody(required = false) Map<String, Object> body,
                         @RequestParam(required = false) String query,
                         @RequestParam(required = false) String provider,
                         @RequestParam(required = false) Integer limit) {
        Map<String, Object> values = body == null ? Map.of() : body;
        String text = query == null || query.isBlank() ? text(values.get("query")) : query;
        String chosen = provider == null || provider.isBlank() ? text(values.get("provider")) : provider;
        Integer count = limit == null ? number(values.get("limit")) : limit;
        return service.search(text, chosen, count);
    }

    /** One value of the body as text, or null when it is missing. */
    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String out = String.valueOf(value).trim();
        return out.isEmpty() ? null : out;
    }

    /** One value of the body as a whole number, or null when it is not one. */
    private static Integer number(Object value) {
        String out = text(value);
        if (out == null) {
            return null;
        }
        try {
            return Integer.valueOf(out);
        } catch (NumberFormatException error) {
            return null;
        }
    }
}
