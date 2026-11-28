package com.tactical.core.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.service.TelemetryFeed;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * GET /ws/telemetry - the subscription endpoint. Every frame after the greeting is one
 * telemetry.event per completed model call, so a subscriber sees input and output tokens of the
 * active LLM connection as they are spent. The connection is read-only: an incoming message is
 * ignored, and closing it simply unsubscribes.
 */
@Component
public class TelemetrySocket extends TextWebSocketHandler {

    private final TelemetryFeed feed;
    private final ObjectMapper mapper;

    /** Wires the feed the session joins and the mapper the greeting is written with. */
    public TelemetrySocket(TelemetryFeed feed, ObjectMapper mapper) {
        this.feed = feed;
        this.mapper = mapper;
    }

    /** Subscribes the session and answers with one greeting frame naming what will arrive. */
    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        feed.join(session);
        Map<String, Object> hello = new LinkedHashMap<>();
        hello.put("object", "telemetry.subscribed");
        hello.put("subscribers", feed.subscribers());
        hello.put("message", "every completed model call arrives as a telemetry.event frame");
        hello.put("history", "/api/telemetry");
        session.sendMessage(new TextMessage(mapper.writeValueAsString(hello)));
    }

    /** Unsubscribes the session; a closed socket is never written to again. */
    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        feed.leave(session);
    }
}
