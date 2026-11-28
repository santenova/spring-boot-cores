package com.tactical.core.web;

import com.tactical.core.service.BudgetGuard;
import com.tactical.core.service.TokenUsage;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Token accounting: what the API's model calls cost, and what the day's budget allows. */
@RestController
public class UsageController {

    private final TokenUsage usage;
    private final BudgetGuard budget;

    /** Wires the log the totals are read from and the guard that holds the day's cap. */
    public UsageController(TokenUsage usage, BudgetGuard budget) {
        this.usage = usage;
        this.budget = budget;
    }

    /**
     * GET /api/llm/usage - the calls made, the input and output tokens over all of them, the
     * per-model and per-key breakdowns, the newest calls and the budget of the active endpoint.
     * limit bounds the recent list.
     */
    @GetMapping("/api/llm/usage")
    public Map<String, Object> usage(@RequestParam(name = "limit", defaultValue = "20") int limit) {
        Map<String, Object> out = usage.summary(limit);
        out.put("budget", budget.state());
        return out;
    }
}
