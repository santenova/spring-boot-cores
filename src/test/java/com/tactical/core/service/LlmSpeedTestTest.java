package com.tactical.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The ranking of the speed test, checked on the rows it produces: the order is the probe time
 * alone, so a slow probe with a good chat history cannot win, and the fastest row is always the
 * first row of the ranking.
 */
class LlmSpeedTestTest {

    /** A ping row as the service builds it: the host, whether it answered, its probe and its recent chat time. */
    private static Map<String, Object> row(String endpoint, boolean ok, long ms, Long usageMs) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("endpoint", endpoint);
        row.put("ok", ok);
        row.put("ms", ms);
        row.put("score", ms);
        row.put("usageMs", usageMs);
        row.put("usageCalls", usageMs == null ? 0 : 5);
        return row;
    }

    @Test
    void ranksOnTheProbeSoTheFastestHostIsFirst() {
        List<Map<String, Object>> pings = new ArrayList<>(List.of(
                row("ollama-docker", true, 1200, 900L),
                row("ollama-host", true, 90, null),
                row("ollama", true, 400, 350L)));
        Map<String, Object> fastest = LlmSpeedTest.rank(pings);
        assertNotNull(fastest);
        assertEquals("ollama-host", fastest.get("endpoint"));
        assertEquals("ollama-host", pings.get(0).get("endpoint"));
        assertEquals(1, fastest.get("rank"));
        assertEquals("ollama", pings.get(1).get("endpoint"));
        assertEquals("ollama-docker", pings.get(2).get("endpoint"));
        assertEquals(3, pings.get(2).get("rank"));
    }

    @Test
    void aSlowerProbeIsNotPromotedByGoodChatTimings() {
        List<Map<String, Object>> pings = new ArrayList<>(List.of(
                row("ollama-host", true, 200, 4000L),
                row("ollama-docker", true, 800, 120L)));
        LlmSpeedTest.rank(pings);
        // the docker host has by far the better chat history and still ranks behind: the probe is
        // the one measurement both hosts were taken by
        assertEquals("ollama-host", pings.get(0).get("endpoint"));
        assertEquals("ollama-docker", pings.get(1).get("endpoint"));
    }

    @Test
    void aHostThatFailedIsListedLastWithoutARank() {
        List<Map<String, Object>> pings = new ArrayList<>(List.of(
                row("ollama-https", false, 0, null),
                row("ollama-host", true, 150, null)));
        Map<String, Object> fastest = LlmSpeedTest.rank(pings);
        assertNotNull(fastest);
        assertEquals("ollama-host", fastest.get("endpoint"));
        assertEquals("ollama-host", pings.get(0).get("endpoint"));
        assertFalse(pings.get(1).containsKey("rank"));
        assertNull(pings.get(1).get("rank"));
    }

    @Test
    void aRunWhereNoHostAnsweredHasNoFastest() {
        List<Map<String, Object>> pings = new ArrayList<>(List.of(
                row("ollama-host", false, 0, null),
                row("ollama-ngrok", false, 0, null)));
        assertNull(LlmSpeedTest.rank(pings));
    }

    @Test
    void theThisMachineHostStaysInTheDefaultFamily() {
        // ollama-host is the Ollama installed on this machine, reached at host.docker.internal: a
        // default run must keep measuring it, because it is the fast path from inside a container
        assertTrue(LlmSpeedTest.inFamily("ollama-host"));
        assertTrue(LlmSpeedTest.inFamily("ollama-docker"));
        assertFalse(LlmSpeedTest.inFamily("openai"));
        assertFalse(LlmSpeedTest.inFamily(null));
    }
}
