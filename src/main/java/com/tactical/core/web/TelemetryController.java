package com.tactical.core.web;

import com.tactical.core.service.BudgetGuard;
import com.tactical.core.service.TelemetryFeed;
import com.tactical.core.service.TokenUsage;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Global telemetry: the usage records of every LLM connection as an OpenAI-style list, and the
 * same records live over the WebSocket the greeting names.
 */
@RestController
public class TelemetryController {

    private final TokenUsage usage;
    private final TelemetryFeed feed;
    private final BudgetGuard budget;

    /** Wires the log the records are read from, the feed and the day's token cap. */
    public TelemetryController(TokenUsage usage, TelemetryFeed feed, BudgetGuard budget) {
        this.usage = usage;
        this.feed = feed;
        this.budget = budget;
    }

    /**
     * GET /api/telemetry - the newest usage records as data, newest first, with the totals of the
     * whole log beside them. The shape follows the OpenAI list envelope: object, data, has_more.
     * limit bounds the records (20 by default, 200 at most). A live subscriber reads the same
     * records as telemetry.event frames on /ws/telemetry.
     */
    @GetMapping("/api/telemetry")
    public Map<String, Object> telemetry(@RequestParam(name = "limit", defaultValue = "20") int limit) {
        Map<String, Object> summary = usage.summary(limit);
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("object", "usage.totals");
        totals.put("calls", summary.get("calls"));
        totals.put("prompt_tokens", summary.get("prompt_tokens"));
        totals.put("completion_tokens", summary.get("completion_tokens"));
        totals.put("total_tokens", summary.get("total_tokens"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("object", "list");
        out.put("data", summary.get("recent"));
        out.put("totals", totals);
        out.put("models", summary.get("models"));
        out.put("has_more", false);
        out.put("subscribers", feed.subscribers());
        out.put("websocket", "/ws/telemetry");
        // what the active endpoint has spent today, so a panel can show the cap beside the totals
        out.put("budget", budget.state());
        return out;
    }
}
