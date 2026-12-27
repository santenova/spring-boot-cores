package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import com.tactical.core.config.TacticalProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * The LLM endpoints the service can talk to: one entry per OpenAI-compatible host, each with the
 * two model names it serves, and exactly one of them active. The index starts from
 * tactical.llm.endpoints, always carries a local ollama entry, and is edited at runtime over
 * /api/llm/endpoints, so a provider is switched without a restart and without a rebuild.
 */
@Service
public class LlmEndpoints {

    /**
     * One OpenAI-compatible host: an id to select it by, where it answers, its two models, and
     * whether its certificate is self-signed - a local HTTPS proxy is, and is reached with a
     * client that accepts that one certificate.
     */
    public record LlmEndpoint(String id, String label, String baseUrl, String apiKey, String chatModel,
                              String embeddingModel, boolean insecure) {
    }

    private final TacticalProperties props;
    private final Map<String, LlmEndpoint> endpoints = new LinkedHashMap<>();
    private final Map<String, Long> budgets = new LinkedHashMap<>();
    private String active;

    /** Wires the configuration the index is seeded from, then seeds it. */
    public LlmEndpoints(TacticalProperties props) {
        this.props = props;
        seed();
    }

    /**
     * Reads tactical.llm, then makes sure the local ollama host is always in the index. An entry
     * marked active: true becomes the active host, so the seed ships the localhost entry active
     * and every other host inactive; tactical.llm.active is the fallback when none is flagged.
     */
    private void seed() {
        TacticalProperties.Llm llm = props.llm();
        String flagged = null;
        if (llm != null && llm.endpoints() != null) {
            for (TacticalProperties.LlmEndpoint entry : llm.endpoints()) {
                if (entry == null || entry.id() == null || entry.id().isBlank()) {
                    continue;
                }
                String id = slug(entry.id());
                endpoints.put(id, new LlmEndpoint(id, label(entry.label(), id), base(entry.baseUrl()),
                        entry.apiKey(),
                        model(entry.chatModel(), props.ollama().chatModel()),
                        model(entry.embeddingModel(), props.ollama().embeddingModel()),
                        entry.insecure()));
                if (entry.active() && flagged == null) {
                    flagged = id;
                }
            }
        }
        if (!endpoints.containsKey("ollama")) {
            LlmEndpoint local = local();
            endpoints.put(local.id(), local);
        }
        for (String id : endpoints.keySet()) {
            budgets.putIfAbsent(id, defaultBudget());
        }
        active = pick(flagged != null ? flagged : (llm == null ? null : llm.active()));
    }

    /** The local host the ollama entry always describes, read from tactical.ollama. */
    private LlmEndpoint local() {
        return new LlmEndpoint("ollama", "Ollama (local)", base(props.ollama().baseUrl()),
                props.ollama().apiKey(), props.ollama().chatModel(), props.ollama().embeddingModel(),
                false);
    }

    /** The active id: the configured one when it is in the index, otherwise the first entry. */
    private String pick(String wanted) {
        if (wanted != null && !wanted.isBlank() && endpoints.containsKey(slug(wanted))) {
            return slug(wanted);
        }
        return endpoints.isEmpty() ? "ollama" : endpoints.keySet().iterator().next();
    }

    /** Every endpoint in the index, the active one flagged, a token never returned. */
    public synchronized List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (LlmEndpoint endpoint : endpoints.values()) {
            out.add(view(endpoint));
        }
        return out;
    }

    /** The id every model call goes to. */
    public synchronized String activeId() {
        return active;
    }

    /** The endpoint every model call goes to; the configured ollama host if the index is empty. */
    public synchronized LlmEndpoint active() {
        LlmEndpoint endpoint = endpoints.get(active);
        return endpoint == null ? local() : endpoint;
    }

    /** Every endpoint with its token, for a caller that must reach each host itself. */
    public synchronized List<LlmEndpoint> all() {
        return new ArrayList<>(endpoints.values());
    }

    /** One endpoint by id, or null when the index does not hold it. */
    public synchronized LlmEndpoint byId(String id) {
        return id == null || id.isBlank() ? null : endpoints.get(slug(id));
    }

    /**
     * Defines or replaces one endpoint: the id comes from the body or from the label, slugged, and
     * the token of an entry being replaced is kept when the body sends none.
     */
    public synchronized Map<String, Object> define(Map<String, Object> body) {
        String id = slug(text(body, "id", text(body, "label", "")));
        if (id.isBlank()) {
            throw new ApiException(400, "An endpoint needs an id or a label");
        }
        String baseUrl = text(body, "baseUrl", text(body, "base-url", ""));
        if (baseUrl.isBlank()) {
            throw new ApiException(400, "An endpoint needs a baseUrl");
        }
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            throw new ApiException(400, "A baseUrl must start with http:// or https://");
        }
        LlmEndpoint previous = endpoints.get(id);
        LlmEndpoint endpoint = new LlmEndpoint(id,
                label(text(body, "label", ""), id),
                base(baseUrl),
                text(body, "apiKey", text(body, "api-key",
                        previous == null || previous.apiKey() == null ? "" : previous.apiKey())),
                model(text(body, "chatModel", text(body, "chat-model", "")), props.ollama().chatModel()),
                model(text(body, "embeddingModel", text(body, "embedding-model", "")),
                        props.ollama().embeddingModel()),
                flag(body.get("insecure"), previous != null && previous.insecure()));
        endpoints.put(id, endpoint);
        budgets.put(id, body.get("dailyTokenBudget") instanceof Number given
                ? Math.max(given.longValue(), 0L)
                : budgets.getOrDefault(id, defaultBudget()));
        if (Boolean.TRUE.equals(body.get("active"))) {
            active = id;
        }
        return view(endpoint);
    }

    /** Makes one endpoint the host every model call goes to. */
    public synchronized Map<String, Object> activate(String id) {
        LlmEndpoint endpoint = endpoints.get(slug(id));
        if (endpoint == null) {
            throw new ApiException(404, "No LLM endpoint '" + id + "'");
        }
        active = endpoint.id();
        return view(endpoint);
    }

    /** Removes one endpoint; the last one stays, because a model call needs a host. */
    public synchronized Map<String, Object> remove(String id) {
        String key = slug(id);
        if (!endpoints.containsKey(key)) {
            throw new ApiException(404, "No LLM endpoint '" + id + "'");
        }
        if (endpoints.size() == 1) {
            throw new ApiException(409, "The last LLM endpoint cannot be removed");
        }
        endpoints.remove(key);
        budgets.remove(key);
        if (key.equals(active)) {
            active = endpoints.keySet().iterator().next();
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("removed", key);
        answer.put("active", active);
        return answer;
    }

    /** The daily token cap of one endpoint, zero when it has none. */
    public synchronized long budget(String id) {
        return budgets.getOrDefault(slug(id), 0L);
    }

    /** The cap an endpoint carries when the configuration names none, or it was never given one. */
    private long defaultBudget() {
        return props.budget() == null ? 0L : Math.max(props.budget().dailyTokens(), 0L);
    }

    /** One endpoint as a caller sees it: every field, whether a token is set, and if it is active. */
    private Map<String, Object> view(LlmEndpoint endpoint) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", endpoint.id());
        row.put("label", endpoint.label());
        row.put("baseUrl", endpoint.baseUrl());
        row.put("chatModel", endpoint.chatModel());
        row.put("embeddingModel", endpoint.embeddingModel());
        row.put("apiKey", endpoint.apiKey() == null || endpoint.apiKey().isBlank() ? "none" : "set");
        row.put("insecure", endpoint.insecure());
        row.put("dailyTokenBudget", budgets.getOrDefault(endpoint.id(), 0L));
        row.put("active", endpoint.id().equals(active));
        return row;
    }

    /** A body field as text, with a fallback when it is missing or blank. */
    private static String text(Map<String, Object> body, String key, String fallback) {
        Object value = body == null ? null : body.get(key);
        String text = value == null ? "" : String.valueOf(value).trim();
        return text.isBlank() ? fallback : text;
    }

    /** A base URL without its trailing slashes, falling back to the configured ollama host. */
    private String base(String value) {
        String url = value == null || value.isBlank() ? props.ollama().baseUrl() : value.trim();
        return url.replaceAll("/+$", "");
    }

    /** A model name, falling back to the configured one when the entry names none. */
    private static String model(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    /** A body flag: absent keeps the entry as it was, so a token or a flag is never lost. */
    private static boolean flag(Object value, boolean fallback) {
        if (value instanceof Boolean given) {
            return given;
        }
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value).trim());
    }

    /** A display label, falling back to the id. */
    private static String label(String value, String id) {
        return value == null || value.isBlank() ? id : value.trim();
    }

    /** An id from a name: lowercase, every run of other characters folded to one dash. */
    static String slug(String value) {
        return value == null ? "" : value.trim().toLowerCase().replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-+|-+$)", "");
    }
}
