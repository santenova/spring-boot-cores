package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import com.tactical.core.config.TacticalProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseCookie;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * The gateway itself: a Keycloak login becomes a session, the session carries a key issued for it
 * alone, every request is checked against that session, and every step is written to the audit
 * trail. A session is never extended by traffic - it expires at the second it was issued for - so a
 * lost laptop stops working on its own, and a logout or a revocation stops it sooner.
 */
@Service
public class SessionService {

    /** What one check decided: the session, the reason when it refused, and how it was presented. */
    public record Result(boolean ok, SessionKeyStore.Session session, String reason, boolean viaCookie) {
    }

    private final SessionKeyStore store;
    private final SessionAuditLog audit;
    private final KeycloakOidc oidc;
    private final TacticalProperties props;

    /** Wires the store, the audit trail and the Keycloak client. */
    public SessionService(SessionKeyStore store, SessionAuditLog audit, KeycloakOidc oidc,
                          TacticalProperties props) {
        this.store = store;
        this.audit = audit;
        this.oidc = oidc;
        this.props = props;
    }

    /** The session block of the configuration. */
    public TacticalProperties.Session config() {
        return props.session();
    }

    /** Whether the gateway enforces a login at all; off, every request is let through unchanged. */
    public boolean enabled() {
        return config() != null && config().enabled();
    }

    /**
     * Whether the gateway only watches. In observe mode every request is written to the trail and
     * none is refused: Keycloak still names whoever presented a credential, and a caller without one
     * is recorded as anonymous rather than turned away. Enforcement is the default; the switch is
     * tactical.session.mode, SESSION_MODE in the environment.
     */
    public boolean observing() {
        return enabled() && config().mode() != null && "observe".equalsIgnoreCase(config().mode().trim());
    }

    /**
     * The session a credential names, or null when it is missing, unknown or no longer active. It
     * writes nothing: observe mode asks this to put a name on a request, never to judge it.
     */
    public SessionKeyStore.Session peek(String presented) {
        if (presented == null || presented.isBlank()) {
            return null;
        }
        SessionKeyStore.Session session = store.byKey(presented).orElse(null);
        if (session == null || !session.active(Instant.now())) {
            return null;
        }
        return session;
    }

    /**
     * Observe mode's one line per request, in the same trail as the logins: the route, the verb and
     * whoever made the call, or anonymous when it carried no usable credential. Nothing is refused
     * here, which is the whole point of the mode.
     */
    public void observe(SessionKeyStore.Session session, String method, String route) {
        audit.record("REQUEST", session == null ? "anonymous" : "allowed",
                session == null ? null : session.id(),
                session == null ? null : session.username(),
                route, method);
    }

    /** The cookie a browser carries its session key in. */
    public String cookieName() {
        return config() == null || config().cookieName() == null ? "tactical_session" : config().cookieName();
    }

    /** Whether the cookie is marked Secure: true whenever the redirect URI is https. */
    public boolean secureCookie() {
        String redirect = config() == null ? null : config().redirectUri();
        return redirect != null && redirect.startsWith("https://");
    }

    /** Issues the session for a finished login, and audits the key it was issued with. */
    public SessionKeyStore.Issued create(String userId, String username, String email,
                                         String keycloakSessionId, List<String> roles) {
        Instant now = Instant.now();
        Instant expires = now.plus(config().ttl() == null ? Duration.ofMinutes(60) : config().ttl());
        SessionKeyStore.Issued issued = store.issue(userId, username, email, keycloakSessionId, roles, now, expires);
        audit.record("KEY_ISSUED", "issued", issued.session().id(), username, null,
                "key " + issued.session().keyId() + " expires " + expires);
        return issued;
    }

    /** Checks one presented credential: the cookie a browser sends, or the key a client sends. */
    public Result authenticate(String presented, boolean viaCookie, String route) {
        Instant now = Instant.now();
        SessionKeyStore.Session session = store.byKey(presented).orElse(null);
        if (session == null) {
            audit.record("REQUEST_DENIED", "denied", null, null, route, "no valid session");
            return new Result(false, null, "A session is required: log in at /api/session/login", viaCookie);
        }
        if (session.revoked()) {
            audit.record("REQUEST_DENIED", "revoked", session.id(), session.username(), route,
                    "session revoked: " + session.revokedReason());
            return new Result(false, session, "This session was revoked: " + session.revokedReason(), viaCookie);
        }
        if (!session.expiresAt().isAfter(now)) {
            audit.record("REQUEST_DENIED", "expired", session.id(), session.username(), route,
                    "expired at " + session.expiresAt());
            return new Result(false, session, "This session expired: log in again", viaCookie);
        }
        SessionKeyStore.Session touched = store.touch(session);
        audit.record("REQUEST_ALLOWED", "allowed", touched.id(), touched.username(), route,
                viaCookie ? "cookie" : "key " + touched.keyId());
        return new Result(true, touched, null, viaCookie);
    }

    /** Ends a session: idempotent, so a second logout is a success and never an error. */
    public Map<String, Object> logout(String presented, String route) {
        SessionKeyStore.Session session = store.byKey(presented).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        if (session == null) {
            audit.record("LOGOUT", "no-session", null, null, route, "nothing to end");
            out.put("loggedOut", true);
            out.put("alreadyEnded", true);
            return out;
        }
        SessionKeyStore.Session revoked = store.revoke(session, "logout");
        audit.record("LOGOUT", "logout", revoked.id(), revoked.username(), route, "ended by the user");
        out.put("loggedOut", true);
        out.put("session", revoked.id());
        out.put("user", revoked.username());
        out.put("keycloakLogout", oidc.logoutUrl(home()));
        return out;
    }

    /** Revokes another session on an administrator's order, and audits who ordered it. */
    public Map<String, Object> revoke(String id, String actor, String reason) {
        SessionKeyStore.Session session = store.byId(id)
                .orElseThrow(() -> new ApiException(404, "Unknown session: " + id));
        SessionKeyStore.Session revoked = store.revoke(session, reason == null || reason.isBlank()
                ? "revoked by " + actor : reason);
        audit.record("SESSION_REVOKED", "revoked", revoked.id(), revoked.username(), null,
                "by " + actor + ": " + revoked.revokedReason());
        return revoked.view();
    }

    /** The state a browser needs to render a login bar: who, until when, and nothing secret. */
    public Map<String, Object> status(Result result) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", enabled());
        out.put("mode", observing() ? "observe" : "enforce");
        out.put("authenticated", result.ok());
        out.put("login", "/api/session/login");
        if (!result.ok() || result.session() == null) {
            out.put("reason", result.reason());
            return out;
        }
        SessionKeyStore.Session session = result.session();
        out.put("user", session.username());
        out.put("email", session.email());
        out.put("roles", session.roles());
        out.put("admin", isAdmin(session));
        out.put("keyId", session.keyId());
        out.put("issuedAt", session.issuedAt().toString());
        out.put("expiresAt", session.expiresAt().toString());
        out.put("requests", session.requests());
        out.put("csrf", session.csrf());
        return out;
    }

    /** Whether a session may see and revoke other sessions: a realm role, or a configured name. */
    public boolean isAdmin(SessionKeyStore.Session session) {
        if (session == null) {
            return false;
        }
        if (session.roles() != null
                && (session.roles().contains("tactical-admin") || session.roles().contains("admin"))) {
            return true;
        }
        return config().admins() != null && config().admins().contains(session.username());
    }

    /** The page a logout returns to: the redirect URI without its callback path. */
    public String home() {
        String redirect = config() == null ? null : config().redirectUri();
        if (redirect == null || redirect.isBlank()) {
            return "/";
        }
        int index = redirect.indexOf("/api/");
        return index > 0 ? redirect.substring(0, index + 1) : redirect;
    }

    /** Whether a presented CSRF token matches the one the session was issued with. */
    public boolean csrfMatches(SessionKeyStore.Session session, String token) {
        return session != null && token != null && !token.isBlank() && token.equals(session.csrf());
    }

    /** The cookie a login sets, and a logout clears with a zero max age. */
    public ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(cookieName(), value)
                .httpOnly(true)
                .secure(secureCookie())
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
    }

    /** Drops sessions that expired long ago, so an unattended service does not hold them forever. */
    @Scheduled(fixedDelay = 600000)
    public void sweep() {
        int removed = store.sweep(Instant.now());
        if (removed > 0) {
            audit.record("SWEPT", "expired", null, null, null, removed + " sessions removed");
        }
    }
}
