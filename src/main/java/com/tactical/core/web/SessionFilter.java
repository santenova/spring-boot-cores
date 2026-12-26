package com.tactical.core.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.service.SessionService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The gate every request passes through when the gateway is on: a valid session cookie or session
 * key, or a 401 in the API's own error envelope. The endpoints that start and end a login are open,
 * and so is the health probe the container waits on, because a liveness check cannot log in first.
 *
 * <p>nginx asks the same question at the edge through /internal/session/validate, so this filter is
 * the second line rather than the only one: a call that reaches port 8080 directly is checked here
 * exactly as a proxied one is.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class SessionFilter extends OncePerRequestFilter {

    /** The paths that must answer without a session, or a login could never begin. */
    private static final List<String> OPEN = List.of(
            "/api/session/login",
            "/api/session/callback",
            "/api/session/status",
            "/api/session/logout",
            "/api/health");

    /** The verbs a browser can be tricked into sending, which therefore need the CSRF token. */
    private static final List<String> STATEFUL = List.of("POST", "PUT", "PATCH", "DELETE");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SessionService service;

    /** Wires the gateway. */
    public SessionFilter(SessionService service) {
        this.service = service;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!service.enabled() || OPEN.contains(path) || path.startsWith("/internal/")) {
            chain.doFilter(request, response);
            return;
        }
        if (service.observing()) {
            watch(request, path);
            chain.doFilter(request, response);
            return;
        }

        String cookie = cookie(request);
        String bearer = bearer(request);
        boolean viaCookie = cookie != null && !cookie.isBlank();
        String presented = viaCookie ? cookie : bearer;

        SessionService.Result result = service.authenticate(presented, viaCookie, path);
        if (!result.ok()) {
            refuse(response, result.reason());
            return;
        }
        if (viaCookie && STATEFUL.contains(request.getMethod())
                && !service.csrfMatches(result.session(), request.getHeader("X-CSRF-Token"))) {
            refuse(response, "A CSRF token is required: send the session's csrf value as X-CSRF-Token");
            return;
        }
        chain.doFilter(request, response);
    }

    /**
     * Observe mode: the request is written to the trail and always let through. A credential that is
     * presented is resolved first, so the line names who called; one that is missing, stale or
     * revoked is recorded as anonymous rather than refused. The liveness probe and the login bar's
     * own poll are skipped, because they would drown the trail without saying anything.
     */
    private void watch(HttpServletRequest request, String path) {
        if ("/api/health".equals(path) || "/api/session/status".equals(path)) {
            return;
        }
        String cookie = cookie(request);
        boolean viaCookie = cookie != null && !cookie.isBlank();
        String presented = viaCookie ? cookie : bearer(request);
        service.observe(service.peek(presented), request.getMethod(), path);
    }

    /** The session key a browser carries, or null when it carries none. */
    private String cookie(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return null;
        }
        for (Cookie cookie : request.getCookies()) {
            if (cookie.getName().equals(service.cookieName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    /** The session key a client presents as a bearer token, or null when it presents none. */
    private static String bearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        return header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : null;
    }

    /** Answers 401 in the envelope the rest of the API uses, with the way back to a login. */
    private static void refuse(HttpServletResponse response, String reason) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", reason);
        body.put("status", 401);
        body.put("login", "/api/session/login");
        response.setStatus(401);
        response.setHeader("X-Session-Login", "/api/session/login");
        response.setContentType("application/json");
        MAPPER.writeValue(response.getOutputStream(), body);
    }
}
