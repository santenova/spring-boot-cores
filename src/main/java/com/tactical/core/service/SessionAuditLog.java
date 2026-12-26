package com.tactical.core.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Service;

/**
 * The audit trail of the gateway: one entry per login, key issuance, allowed request, refusal,
 * expiry, logout and administrator action, with the identity, the session, the route, the outcome
 * and the second it happened. Entries are kept newest first in a bounded list - a store that cannot
 * grow is a store that cannot fill the heap - while the counters keep the totals of the whole run.
 *
 * <p>Key material is never passed in, so it can never be written here.
 */
@Service
public class SessionAuditLog {

    /** How many entries are kept; older ones fall off the end. */
    public static final int CAPACITY = 5000;

    private final Deque<Map<String, Object>> entries = new ConcurrentLinkedDeque<>();
    private final AtomicLong seq = new AtomicLong();
    private final Map<String, AtomicLong> outcomes = new LinkedHashMap<>();

    /** Records one event and returns the entry it wrote. */
    public Map<String, Object> record(String event, String outcome, String sessionId, String user,
                                      String route, String detail) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("n", seq.incrementAndGet());
        entry.put("at", Instant.now().toString());
        entry.put("event", event);
        entry.put("outcome", outcome);
        entry.put("session", sessionId);
        entry.put("user", user);
        entry.put("route", route);
        entry.put("detail", detail);
        entries.addFirst(entry);
        while (entries.size() > CAPACITY) {
            entries.pollLast();
        }
        outcomes.computeIfAbsent(outcome, key -> new AtomicLong()).incrementAndGet();
        return entry;
    }

    /** The newest entries, optionally narrowed to one user or one outcome. */
    public List<Map<String, Object>> list(int limit, String user, String outcome) {
        List<Map<String, Object>> out = new ArrayList<>();
        int cap = limit <= 0 ? 50 : Math.min(limit, CAPACITY);
        for (Map<String, Object> entry : entries) {
            if (user != null && !user.isBlank() && !user.equals(entry.get("user"))) {
                continue;
            }
            if (outcome != null && !outcome.isBlank() && !outcome.equals(entry.get("outcome"))) {
                continue;
            }
            out.add(entry);
            if (out.size() >= cap) {
                break;
            }
        }
        return out;
    }

    /** How many entries were recorded per outcome, over the whole run. */
    public Map<String, Long> counts() {
        Map<String, Long> out = new LinkedHashMap<>();
        outcomes.forEach((key, value) -> out.put(key, value.get()));
        return out;
    }

    /** How many entries are held right now. */
    public int size() {
        return entries.size();
    }
}
