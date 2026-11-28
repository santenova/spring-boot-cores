package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.tactical.core.api.ApiException;
import com.tactical.core.config.TacticalProperties;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The daily token cap of the active endpoint. The usage log already holds every call, so what has
 * been spent today is one aggregation over it, cached for half a minute so a burst of calls does
 * not count the log once per call. In warn mode a spent cap is written to the log and the call
 * still goes through; in block mode the call is refused with 429.
 */
@Service
public class BudgetGuard {

    private static final Logger log = LoggerFactory.getLogger(BudgetGuard.class);

    /** How long a read of today's spend is reused, so a burst costs one query, not one per call. */
    private static final long CACHE_MS = 30000L;

    /** One endpoint's spend as it was read, and when. */
    private record Cached(long used, long at) {
    }

    private final EsClient es;
    private final LlmEndpoints endpoints;
    private final TacticalProperties props;
    private final Map<String, Cached> cache = new LinkedHashMap<>();

    /** Wires the cluster the spend is read from, the endpoint index and the configured mode. */
    public BudgetGuard(EsClient es, LlmEndpoints endpoints, TacticalProperties props) {
        this.es = es;
        this.endpoints = endpoints;
        this.props = props;
    }

    /** Called before every model call: refuses it when the cap is spent and the mode is block. */
    public void check() {
        Map<String, Object> state = state();
        if (Boolean.TRUE.equals(state.get("blocked"))) {
            throw new ApiException(429, "The daily token budget of " + state.get("endpoint") + " is spent ("
                    + state.get("used") + " of " + state.get("dailyTokens") + " tokens today) - raise it with "
                    + "POST /api/llm/endpoints, or wait for the next day");
        }
        if (Boolean.TRUE.equals(state.get("exceeded"))) {
            log.warn("Daily token budget of {} is spent ({} of {}) - the call went through in warn mode",
                    state.get("endpoint"), state.get("used"), state.get("dailyTokens"));
        }
    }

    /** What the active endpoint has spent today, its cap, and what the cap does when it is reached. */
    public Map<String, Object> state() {
        String endpoint = endpoints.activeId();
        long cap = endpoints.budget(endpoint);
        long used = used(endpoint);
        String mode = props.budget() == null || props.budget().mode() == null
                ? "warn"
                : props.budget().mode().trim().toLowerCase(Locale.ROOT);
        boolean exceeded = cap > 0 && used >= cap;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("endpoint", endpoint);
        out.put("mode", mode);
        out.put("dailyTokens", cap);
        out.put("used", used);
        out.put("remaining", cap <= 0 ? -1 : Math.max(cap - used, 0));
        out.put("exceeded", exceeded);
        out.put("blocked", exceeded && "block".equals(mode));
        out.put("day", LocalDate.now().toString());
        return out;
    }

    /** Today's tokens of one endpoint, read from the usage log at most once every half minute. */
    private synchronized long used(String endpoint) {
        long now = System.currentTimeMillis();
        Cached cached = cache.get(endpoint);
        if (cached != null && now - cached.at() < CACHE_MS) {
            return cached.used();
        }
        long used = read(endpoint);
        cache.put(endpoint, new Cached(used, now));
        return used;
    }

    /** One aggregation over the calls of today: their total tokens, summed by the cluster. */
    private long read(String endpoint) {
        long startOfDay = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toEpochSecond();
        Map<String, Object> spent = new LinkedHashMap<>();
        spent.put("filter", Map.of("bool", Map.of("must", List.of(
                Map.of("match", Map.of("endpoint", endpoint)),
                Map.of("range", Map.of("created", Map.of("gte", startOfDay)))))));
        spent.put("aggs", Map.of("total", Map.of("sum", Map.of("field", "total_tokens"))));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 0);
        body.put("aggs", Map.of("spent", spent));
        try {
            EsClient.EsResponse response = es.raw("POST", "/" + TokenUsage.INDEX + "/_search", body);
            if (!response.ok()) {
                return 0L;
            }
            JsonNode json = es.require(response, "Token budget");
            return json.path("aggregations").path("spent").path("total").path("value").asLong(0);
        } catch (RuntimeException error) {
            // a cluster that cannot be read never blocks a model call
            return 0L;
        }
    }
}
