package com.tactical.core.web;

import com.tactical.core.service.TokenUsage;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Token accounting: what the API's model calls cost, read back in one call. */
@RestController
public class UsageController {

    private final TokenUsage usage;

    /** Wires the log the totals are read from. */
    public UsageController(TokenUsage usage) {
        this.usage = usage;
    }

    /**
     * GET /api/llm/usage - the calls made, the input and output tokens over all of them, the
     * per-model breakdown and the newest calls, newest first. limit bounds the recent list.
     */
    @GetMapping("/api/llm/usage")
    public Map<String, Object> usage(@RequestParam(name = "limit", defaultValue = "20") int limit) {
        return usage.summary(limit);
    }
}
