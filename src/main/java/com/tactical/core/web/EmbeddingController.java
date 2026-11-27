package com.tactical.core.web;

import com.tactical.core.service.EmbeddingBenchmark;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * POST /api/llm/embeddings/benchmark - one probe embedded on every model of the endpoint index,
 * each call timed, the fastest reported and optionally activated.
 */
@RestController
@RequestMapping("/api/llm/embeddings")
public class EmbeddingController {

    private final EmbeddingBenchmark benchmark;

    public EmbeddingController(EmbeddingBenchmark benchmark) {
        this.benchmark = benchmark;
    }

    /**
     * Body, all optional: text (the probe), runs (repeats per model, 2 by default and at most 5),
     * models (names to test on every endpoint, the endpoint's own embedding model by default),
     * activate (make the endpoint of the fastest model the active one).
     */
    @PostMapping("/benchmark")
    public Map<String, Object> benchmark(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> request = body == null ? Map.of() : body;
        return benchmark.run(text(request.get("text")), number(request.get("runs")),
                models(request.get("models")), Boolean.TRUE.equals(request.get("activate")));
    }

    /** The probe as text, or null when the body carried none. */
    private static String text(Object value) {
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value).trim();
    }

    /** The repeat count, or null when the body carried none. */
    private static Integer number(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null || String.valueOf(value).isBlank()
                    ? null
                    : Integer.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    /** The model names as a list, from a JSON array or a comma-separated string. */
    private static List<String> models(Object value) {
        List<String> out = new ArrayList<>();
        if (value == null) {
            return out;
        }
        if (value instanceof List<?> items) {
            for (Object item : items) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
            return out;
        }
        for (String part : String.valueOf(value).split(",")) {
            if (!part.isBlank()) {
                out.add(part.trim());
            }
        }
        return out;
    }
}
