package com.tactical.core.config;

import com.tactical.core.web.TelemetrySocket;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** Publishes the telemetry subscription socket beside the REST API. */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final TelemetrySocket telemetry;

    /** Wires the socket the registry serves. */
    public WebSocketConfig(TelemetrySocket telemetry) {
        this.telemetry = telemetry;
    }

    /**
     * /ws/telemetry is the one socket: ws://localhost:8080/ws/telemetry. Origins are opened the
     * same way the API is, so the browser app can subscribe from another origin in development.
     */
    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(telemetry, "/ws/telemetry").setAllowedOriginPatterns("*");
    }
}
