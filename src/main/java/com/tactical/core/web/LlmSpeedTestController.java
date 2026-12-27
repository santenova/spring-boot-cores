package com.tactical.core.web;

import com.tactical.core.service.LlmSpeedTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * POST /api/llm/speed-test - the hosts of the endpoint index pinged and ranked. With no ids it
 * pings the Ollama family the index ships with; ids narrows the run to the hosts it names, which is
 * how a subset such as ollama-host and ollama-docker alone is compared.
 */
@RestController
@RequestMapping("/api/llm")
public class LlmSpeedTestController {

    private final LlmSpeedTest speeds;

    /** Wires the speed test this endpoint runs. */
    public LlmSpeedTestController(LlmSpeedTest speeds) {
        this.speeds = speeds;
    }

    /** ids, runs and probe are all optional: each one has a default of its own. */
    @PostMapping("/speed-test")
    public Map<String, Object> run(@RequestBody(required = false) Map<String, Object> body) {
        return speeds.run(ids(body), number(body, "runs"), text(body, "probe"));
    }

    /** The ids to ping: a list, or one id as a comma-separated string. */
    private static List<String> ids(Map<String, Object> body) {
        Object value = body == null ? null : body.get("ids");
        List<String> ids = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    ids.add(String.valueOf(item).trim());
                }
            }
        } else if (value != null) {
            for (String part : String.valueOf(value).split(",")) {
                if (!part.isBlank()) {
                    ids.add(part.trim());
                }
            }
        }
        return ids;
    }

    /** One body field as text, with a missing one read as empty. */
    private static String text(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** One body field as a number, with a missing one read as null so the service applies its own. */
    private static Integer number(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? null : Integer.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException error) {
            return null;
        }
    }
}
