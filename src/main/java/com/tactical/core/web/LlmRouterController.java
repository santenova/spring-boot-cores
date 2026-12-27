package com.tactical.core.web;

import com.tactical.core.service.LlmRouter;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * POST /api/llm/route - one prompt answered by the fastest working endpoint of the index: the
 * Ollama hosts are pinged and ranked (kept five minutes, or re-tested when refresh is true), the
 * fastest is called, and a host that fails is passed over for the next fastest. GET
 * /api/llm/fastest reads that ranking without running a test.
 */
@RestController
@RequestMapping("/api/llm")
public class LlmRouterController {

    private final LlmRouter router;

    /** Wires the router this endpoint asks. */
    public LlmRouterController(LlmRouter router) {
        this.router = router;
    }

    /**
     * The ranking the last speed test left, fastest first, with when it was taken. Nothing is
     * pinged: the network's dashboard reads this to show the fastest host it would use now.
     */
    @GetMapping("/fastest")
    public Map<String, Object> fastest() {
        return router.report();
    }

    /** The prompt is required; model, refresh and runs are optional. */
    @PostMapping("/route")
    public Map<String, Object> route(@RequestBody Map<String, Object> body) {
        return router.route(text(body, "prompt"), text(body, "model"),
                Boolean.TRUE.equals(body.get("refresh")), number(body.get("runs")));
    }

    /** One body field as text, with a missing one read as empty. */
    private static String text(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** One body field as a number, with a missing one read as null so the service applies its own. */
    private static Integer number(Object value) {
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
