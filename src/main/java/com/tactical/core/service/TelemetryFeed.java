package com.tactical.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The global telemetry feed: every model call the API completes is broadcast to every open
 * WebSocket as one telemetry.event frame, so a subscriber sees the input and output tokens of the
 * active LLM connection as they are spent instead of polling for them.
 */
@Service
public class TelemetryFeed {

    private static final Logger log = LoggerFactory.getLogger(TelemetryFeed.class);

    private final Set<WebSocketSession> sessions = new CopyOnWriteArraySet<>();
    private final ObjectMapper mapper;

    /** Wires the mapper the frames are written with. */
    public TelemetryFeed(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** A session subscribed to the feed; called when its handshake completes. */
    public void join(WebSocketSession session) {
        sessions.add(session);
    }

    /** A session that closed, or one that failed to take a frame. */
    public void leave(WebSocketSession session) {
        sessions.remove(session);
    }

    /** How many subscribers are listening right now. */
    public int subscribers() {
        return sessions.size();
    }

    /**
     * Broadcasts one completed call. The frame is a telemetry.event carrying the record as data, so
     * a client tells a live event apart from the subscription greeting. A subscriber that cannot
     * take the frame is dropped instead of failing the call it describes.
     */
    public void publish(Map<String, Object> record) {
        if (sessions.isEmpty()) {
            return;
        }
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("object", "telemetry.event");
        event.put("created", record.get("created"));
        event.put("data", record);
        String payload;
        try {
            payload = mapper.writeValueAsString(event);
        } catch (Exception error) {
            log.warn("Telemetry frame could not be written: {}", error.getMessage());
            return;
        }
        for (WebSocketSession session : sessions) {
            try {
                if (!session.isOpen()) {
                    sessions.remove(session);
                    continue;
                }
                // a session is not safe for concurrent sends, and two calls can complete at once
                synchronized (session) {
                    session.sendMessage(new TextMessage(payload));
                }
            } catch (Exception error) {
                log.debug("Telemetry subscriber dropped: {}", error.getMessage());
                sessions.remove(session);
            }
        }
    }
}
