package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import com.tactical.core.config.TacticalProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * The API keys of the service. One key per client, created over /api/keys, sent as the configured
 * header or as Authorization: Bearer, limited to a number of calls a minute, and named in every
 * usage record the call produces. The keys live in memory beside the persona registry: a restart
 * forgets them, which reopens the port until a key is made again, so a deployment that keeps the
 * gate on stores its keys in its own configuration.
 */
@Service
public class ApiKeyService {

    /** The id a call made outside a request is logged under. */
    public static final String NO_KEY = "none";

    /** One key: what it is called, its secret, its rate, and the counters the listing shows. */
    public static final class Entry {
        String id;
        String name;
        String secret;
        int perMinute;
        long created;
        long calls;
        long tokens;
        long windowStart;
        int windowCount;
    }

    /** The answer to a presented secret: the key it belongs to, or why it was refused. */
    public record Decision(boolean ok, String id, int status, String message) {
    }

    private final TacticalProperties props;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final ThreadLocal<String> current = new ThreadLocal<>();

    /** Wires the configuration that says whether a key is needed and how often one may call. */
    public ApiKeyService(TacticalProperties props) {
        this.props = props;
    }

    /** Whether the service asks for a key at all. */
    public boolean required() {
        return props.security() != null && props.security().enabled();
    }

    /** The header a key travels in. */
    public String headerName() {
        String header = props.security() == null ? null : props.security().header();
        return header == null || header.isBlank() ? "X-API-Key" : header.trim();
    }

    /** Whether no key exists yet: while that is so, a local caller is let through to make the first. */
    public synchronized boolean empty() {
        return entries.isEmpty();
    }

    /** Every key as a caller sees it: the secret is shown once, at creation, and never again. */
    public synchronized List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Entry entry : entries.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", entry.id);
            row.put("name", entry.name);
            row.put("perMinute", entry.perMinute);
            row.put("created", entry.created);
            row.put("calls", entry.calls);
            row.put("tokens", entry.tokens);
            row.put("secret", entry.secret.substring(0, Math.min(8, entry.secret.length())) + "...");
            out.add(row);
        }
        return out;
    }

    /** Creates one key: name and an optional per-minute limit. The secret is returned here only. */
    public synchronized Map<String, Object> create(Map<String, Object> body) {
        Map<String, Object> request = body == null ? Map.of() : body;
        String name = text(request.get("name"));
        String raw = UUID.randomUUID().toString().replace("-", "");
        Entry entry = new Entry();
        entry.id = "key_" + raw.substring(0, 8);
        entry.name = name.isBlank() ? entry.id : name;
        entry.secret = "tac_" + raw.substring(8);
        entry.perMinute = request.get("perMinute") instanceof Number given
                ? Math.max(given.intValue(), 0)
                : 0;
        entry.created = System.currentTimeMillis();
        entries.put(entry.id, entry);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", entry.id);
        out.put("name", entry.name);
        out.put("key", entry.secret);
        out.put("perMinute", entry.perMinute);
        out.put("created", entry.created);
        out.put("note", "keep the key: it is shown once, and every call needs it in " + headerName());
        return out;
    }

    /** Removes one key outright; a call already in flight finishes. */
    public synchronized Map<String, Object> remove(String id) {
        if (entries.remove(id) == null) {
            throw new ApiException(404, "No API key '" + id + "'");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", id);
        out.put("count", entries.size());
        return out;
    }

    /**
     * The key a presented secret belongs to, with its rate limit applied. A missing secret, an
     * unknown one and a spent limit are three different refusals, so a client can tell them apart.
     */
    public synchronized Decision admit(String presented) {
        String secret = presented == null ? "" : presented.trim();
        if (secret.startsWith("Bearer ")) {
            secret = secret.substring(7).trim();
        }
        if (secret.isBlank()) {
            return new Decision(false, NO_KEY, 401, "Send an API key as " + headerName()
                    + ", or as Authorization: Bearer <key>");
        }
        for (Entry entry : entries.values()) {
            if (!entry.secret.equals(secret)) {
                continue;
            }
            entry.calls++;
            if (!allow(entry)) {
                return new Decision(false, entry.id, 429, "The rate limit of " + limit(entry)
                        + " calls a minute is reached for " + entry.name);
            }
            return new Decision(true, entry.id, 200, "");
        }
        return new Decision(false, NO_KEY, 401, "That API key is not known - GET /api/keys lists them");
    }

    /** Adds one call's tokens to the key that made it, so the listing shows what each client spends. */
    public synchronized void charge(String id, int tokens) {
        Entry entry = entries.get(id);
        if (entry == null) {
            return;
        }
        entry.tokens += Math.max(tokens, 0);
    }

    /** The key of the request being served, or the id a call outside a request is logged under. */
    public String currentId() {
        String id = current.get();
        return id == null ? NO_KEY : id;
    }

    /** Puts the key of the request on the thread, for the usage record the call will write. */
    public void current(String id) {
        if (id == null || NO_KEY.equals(id)) {
            current.remove();
        } else {
            current.set(id);
        }
    }

    /** Clears the thread once the request is answered. */
    public void clear() {
        current.remove();
    }

    /** The calls a minute one key may make: its own when it has one, else the configured rate. */
    private int limit(Entry entry) {
        if (entry.perMinute > 0) {
            return entry.perMinute;
        }
        return props.security() == null ? 0 : Math.max(props.security().rateLimitPerMinute(), 0);
    }

    /** A fixed window of a minute per key; a limit of zero means no limit. */
    private boolean allow(Entry entry) {
        int limit = limit(entry);
        if (limit <= 0) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (now - entry.windowStart >= 60000L) {
            entry.windowStart = now;
            entry.windowCount = 0;
        }
        if (entry.windowCount >= limit) {
            return false;
        }
        entry.windowCount++;
        return true;
    }

    /** A body field as trimmed text, empty when it is missing. */
    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
