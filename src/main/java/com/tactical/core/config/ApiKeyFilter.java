package com.tactical.core.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.service.ApiKeyService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The gate in front of the API. It is off by default; with tactical.security.enabled on, every
 * /api call needs a key, the key is limited per minute, and its id is put on the thread so the
 * usage record the call writes names the client that spent the tokens. The documentation page, the
 * chat page, the health probe and the read-only telemetry socket stay open, and while the key
 * index is empty a request from this machine is let through, so the first key can be created.
 */
@Component
@Order(1)
public class ApiKeyFilter extends OncePerRequestFilter {

    /**
     * The paths a caller reaches without a key: the pages, the probe, the live feed and Swagger UI.
     * A prefix also covers everything below it, which is how the UI loads its own resources and the
     * document it reads.
     */
    private static final List<String> OPEN = List.of("/", "/index.html", "/chat", "/favicon.ico",
            "/error", "/api/health", "/api/help", "/ws/telemetry",
            "/swagger-ui.html", "/swagger-ui", "/v3/api-docs");

    /** Whether the request is one of the open paths, or a resource served below one. */
    private static boolean open(String path) {
        for (String prefix : OPEN) {
            if (path.equals(prefix) || path.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }

    private final ApiKeyService keys;
    private final ObjectMapper mapper;

    /** Wires the key index and the mapper a refusal is written with. */
    public ApiKeyFilter(ApiKeyService keys, ObjectMapper mapper) {
        this.keys = keys;
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!keys.required() || open(request.getRequestURI())) {
            chain.doFilter(request, response);
            return;
        }
        if (keys.empty() && isLocal(request.getRemoteAddr())) {
            chain.doFilter(request, response);
            return;
        }
        ApiKeyService.Decision decision = keys.admit(presented(request));
        if (!decision.ok()) {
            refuse(response, decision.status(), decision.message());
            return;
        }
        keys.current(decision.id());
        try {
            chain.doFilter(request, response);
        } finally {
            keys.clear();
        }
    }

    /** The secret the request carries: the configured header first, then the bearer token. */
    private String presented(HttpServletRequest request) {
        String value = request.getHeader(keys.headerName());
        if (value == null || value.isBlank()) {
            value = request.getHeader("Authorization");
        }
        return value;
    }

    /** Whether the request comes from this machine, which is how the first key gets made. */
    private static boolean isLocal(String address) {
        return "127.0.0.1".equals(address) || "::1".equals(address)
                || "0:0:0:0:0:0:0:1".equals(address);
    }

    /** One refusal in the API's error envelope, so a client reads the same shape everywhere. */
    private void refuse(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("type", "invalid_request_error");
        error.put("code", status == 429 ? "rate_limited" : "invalid_api_key");
        response.getWriter().write(mapper.writeValueAsString(Map.of("error", error)));
    }
}
