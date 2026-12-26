package com.tactical.core.web;

import com.tactical.core.api.ApiException;
import com.tactical.core.service.KeycloakOidc;
import com.tactical.core.service.SessionAuditLog;
import com.tactical.core.service.SessionKeyStore;
import com.tactical.core.service.SessionService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The endpoints of the gateway: log in, come back from Keycloak, read the session, log out, rotate
 * the session key, and the administrator's view of every session and of the audit trail. One more
 * endpoint answers nginx rather than a person: /internal/session/validate, which the edge asks
 * before it proxies anything and which is refused without the shared internal token.
 */
@RestController
public class SessionController {

    private final SessionService service;
    private final KeycloakOidc oidc;
    private final SessionAuditLog audit;
    private final SessionKeyStore store;

    /** Wires the gateway, its Keycloak client, the audit trail and the store it lists. */
    public SessionController(SessionService service, KeycloakOidc oidc, SessionAuditLog audit,
                             SessionKeyStore store) {
        this.service = service;
        this.oidc = oidc;
        this.audit = audit;
        this.store = store;
    }

    /** GET /api/session/login - sends the browser to Keycloak, keeping where it should land. */
    @GetMapping("/api/session/login")
    public void login(@RequestParam(required = false) String next, HttpServletResponse response) throws IOException {
        if (!service.enabled()) {
            response.sendRedirect(next == null || next.isBlank() ? "/" : next);
            return;
        }
        String state = oidc.newState(next);
        audit.record("LOGIN_STARTED", "started", null, null, next, "redirected to Keycloak");
        response.sendRedirect(oidc.authorizeUrl(state));
    }

    /** GET /api/session/callback - the code comes back, becomes a session, and sets the cookie. */
    @GetMapping("/api/session/callback")
    public void callback(@RequestParam(required = false) String code,
                         @RequestParam(required = false) String state,
                         HttpServletResponse response) throws IOException {
        String next = oidc.consumeState(state);
        if (next == null) {
            audit.record("LOGIN_DENIED", "denied", null, null, "/api/session/callback",
                    "state was missing, stale or already used");
            throw new ApiException(401, "This login link is stale or was already used: start again at /api/session/login");
        }
        if (code == null || code.isBlank()) {
            audit.record("LOGIN_DENIED", "denied", null, null, "/api/session/callback", "no code in the callback");
            throw new ApiException(401, "The callback carried no code");
        }
        Map<String, Object> tokens = oidc.exchange(code);
        String accessToken = String.valueOf(tokens.getOrDefault("access_token", ""));
        Map<String, Object> claims = oidc.idTokenClaims(String.valueOf(tokens.getOrDefault("id_token", "")));
        Map<String, Object> user = oidc.userInfo(accessToken);

        String username = text(user.get("preferred_username"), text(claims.get("preferred_username"), "unknown"));
        String email = text(user.get("email"), text(claims.get("email"), ""));
        String userId = text(user.get("sub"), text(claims.get("sub"), username));
        String keycloakSession = text(claims.get("sid"), text(claims.get("session_state"), ""));

        SessionKeyStore.Issued issued = service.create(userId, username, email, keycloakSession, oidc.roles(claims));
        Duration ttl = service.config().ttl() == null ? Duration.ofMinutes(60) : service.config().ttl();
        response.addHeader("Set-Cookie", service.cookie(issued.key(), ttl).toString());
        audit.record("LOGIN", "login", issued.session().id(), username, "/api/session/callback",
                "keycloak session " + keycloakSession);
        response.sendRedirect(next);
    }

    /** GET /api/session/status - who is logged in, until when, and the CSRF token to send back. */
    @GetMapping("/api/session/status")
    public Map<String, Object> status(HttpServletRequest request) {
        String presented = presented(request);
        if (!service.enabled()) {
            return service.status(new SessionService.Result(false, null, "The session gateway is switched off", false));
        }
        if (presented == null || presented.isBlank()) {
            // No credential at all is the normal state of a page before its login, so it is answered
            // without writing a refusal into the trail on every poll.
            return service.status(new SessionService.Result(false, null, "Not logged in", false));
        }
        return service.status(service.authenticate(presented, cookie(request) != null, "/api/session/status"));
    }

    /** POST /api/session/logout - ends the session, clears the cookie, and is safe to repeat. */
    @PostMapping("/api/session/logout")
    public Map<String, Object> logout(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> out = service.logout(presented(request), "/api/session/logout");
        response.addHeader("Set-Cookie", service.cookie("", Duration.ZERO).toString());
        return out;
    }

    /** POST /api/session/key/rotate - the one other moment a key is readable: it replaces the old. */
    @PostMapping("/api/session/key/rotate")
    public Map<String, Object> rotate(HttpServletRequest request, HttpServletResponse response) {
        SessionService.Result result = service.authenticate(presented(request), cookie(request) != null,
                "/api/session/key/rotate");
        if (!result.ok()) {
            throw new ApiException(401, result.reason());
        }
        SessionKeyStore.Issued issued = store.rotate(result.session());
        response.addHeader("Set-Cookie", service.cookie(issued.key(), service.config().ttl()).toString());
        audit.record("KEY_ROTATED", "rotated", issued.session().id(), issued.session().username(),
                "/api/session/key/rotate", "key " + issued.session().keyId());
        Map<String, Object> out = issued.session().view();
        out.put("key", issued.key());
        out.put("shown", "once");
        return out;
    }

    /** GET /api/session/sessions - every session, newest first. Administrators only. */
    @GetMapping("/api/session/sessions")
    public Map<String, Object> sessions(HttpServletRequest request) {
        SessionService.Result result = requireAdmin(request, "/api/session/sessions");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (SessionKeyStore.Session session : store.list()) {
            rows.add(session.view());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", rows.size());
        out.put("active", rows.stream().filter(row -> !Boolean.TRUE.equals(row.get("revoked"))).count());
        out.put("you", result.session().id());
        out.put("sessions", rows);
        return out;
    }

    /** DELETE /api/session/sessions/{id} - revokes one session, whoever it belongs to. */
    @DeleteMapping("/api/session/sessions/{id}")
    public Map<String, Object> revoke(@PathVariable String id,
                                      @RequestParam(required = false) String reason,
                                      HttpServletRequest request) {
        SessionService.Result result = requireAdmin(request, "/api/session/sessions/" + id);
        return service.revoke(id, result.session().username(), reason);
    }

    /** GET /api/session/audit - the trail: logins, refusals, expiries, logouts and revocations. */
    @GetMapping("/api/session/audit")
    public Map<String, Object> auditLog(@RequestParam(required = false) Integer limit,
                                        @RequestParam(required = false) String user,
                                        @RequestParam(required = false) String outcome,
                                        HttpServletRequest request) {
        requireAdmin(request, "/api/session/audit");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", audit.size());
        out.put("outcomes", audit.counts());
        out.put("entries", audit.list(limit == null ? 50 : limit, user, outcome));
        return out;
    }

    /**
     * GET /internal/session/validate - what nginx asks before it proxies a request. The shared
     * internal token is required, so a caller that reaches the port directly cannot use it to check
     * keys for free, and the identity is returned in headers the edge forwards upstream.
     */
    @GetMapping("/internal/session/validate")
    public ResponseEntity<Map<String, Object>> validate(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-Original-URI", required = false) String route,
            @RequestHeader(value = "X-Original-Method", required = false) String method,
            HttpServletRequest request) {
        String expected = service.config().internalToken();
        if (expected == null || expected.isBlank() || !expected.equals(token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "The internal token is missing or wrong", "status", 403));
        }
        if (!service.enabled()) {
            return ResponseEntity.ok(Map.of("gateway", "off"));
        }
        if (service.observing()) {
            // Observing: the edge is told who is calling and always let through, so nginx proxies
            // every request and the app writes it to the trail. Nothing is refused at the edge.
            SessionKeyStore.Session seen = service.peek(presented(request));
            String user = seen == null ? "anonymous" : seen.username();
            if (route != null && route.startsWith("/v1/")) {
                // A /v1 call never reaches the app at all - nginx hands it to Ollama - so the edge
                // is the only place it can be written down. The API's own paths are recorded by the
                // filter instead, so no call appears twice.
                service.observe(seen, method == null ? "GET" : method, route);
            }
            return ResponseEntity.ok()
                    .header("X-Session-User", user)
                    .header("X-Session-Key", seen == null ? "" : seen.keyId())
                    .body(Map.of("mode", "observe", "user", user));
        }
        SessionService.Result result = service.authenticate(presented(request), cookie(request) != null,
                route == null ? "unknown" : route);
        if (!result.ok()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", result.reason(), "status", 401));
        }
        return ResponseEntity.ok()
                .header("X-Session-User", result.session().username())
                .header("X-Session-Key", result.session().keyId())
                .header("X-Session-Expires", result.session().expiresAt().toString())
                .body(Map.of("user", result.session().username(), "keyId", result.session().keyId()));
    }

    /** The session of the caller, refused with 401 when there is none and 403 when it is not admin. */
    private SessionService.Result requireAdmin(HttpServletRequest request, String route) {
        SessionService.Result result = service.authenticate(presented(request), cookie(request) != null, route);
        if (!result.ok()) {
            throw new ApiException(401, result.reason());
        }
        if (!service.isAdmin(result.session())) {
            audit.record("ADMIN_DENIED", "denied", result.session().id(), result.session().username(), route,
                    "not an administrator");
            throw new ApiException(403, "This view is for administrators: add the user to tactical.session.admins "
                    + "or grant the realm role tactical-admin");
        }
        return result;
    }

    /** The key a browser carries, or the bearer token a client sends. */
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

    /** The session key presented in the Authorization header, or null. */
    private static String bearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        return header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : null;
    }

    /** Whichever credential was presented, the cookie first. */
    private String presented(HttpServletRequest request) {
        String cookie = cookie(request);
        return cookie != null && !cookie.isBlank() ? cookie : bearer(request);
    }

    /** A claim as text, with a fallback when it is missing. */
    private static String text(Object value, String fallback) {
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }
}
