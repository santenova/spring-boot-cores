package com.tactical.core.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tactical.core.config.TacticalProperties;
import com.tactical.core.service.KeycloakOidc;
import com.tactical.core.service.SessionAuditLog;
import com.tactical.core.service.SessionKeyStore;
import com.tactical.core.service.SessionService;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * The filter at the edge of the service: an anonymous call is refused, a session cookie is let
 * through, a state-changing call from a browser needs its CSRF token, a bearer key needs none, and
 * the endpoints that start a login stay open.
 */
class SessionFilterTest {

    private SessionKeyStore store;
    private SessionService service;
    private SessionFilter filter;

    @BeforeEach
    void setUp() {
        store = new SessionKeyStore();
        SessionAuditLog audit = new SessionAuditLog();
        TacticalProperties.Session session = new TacticalProperties.Session(true, "enforce",
                Duration.ofMinutes(30), "internal-token", "http://localhost:8081/realms/tactical", "", "",
                "tactical", "tactical-api", "secret", "https://localhost/api/session/callback",
                "tactical_session", List.of("test.user"));
        TacticalProperties props = new TacticalProperties(null, null, null, null, null, null, null, null, null,
                null, session);
        service = new SessionService(store, audit, new KeycloakOidc(props), props);
        filter = new SessionFilter(service);
    }

    /** One request, and whether it reached the endpoint behind the filter. */
    private record Call(int status, boolean reached) {
    }

    private Call call(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean reached = new AtomicBoolean(false);
        jakarta.servlet.FilterChain chain = (req, res) -> reached.set(true);
        filter.doFilter(request, response, chain);
        return new Call(response.getStatus(), reached.get());
    }

    @Test
    void anAnonymousCallIsRefused() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/cores");

        Call call = call(request);

        assertEquals(401, call.status());
        assertEquals(false, call.reached());
    }

    @Test
    void aSessionCookieIsLetThrough() throws Exception {
        String key = service.create("user-1", "test.user", "", "", List.of()).key();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/cores");
        request.setCookies(new jakarta.servlet.http.Cookie("tactical_session", key));

        Call call = call(request);

        assertEquals(true, call.reached());
        assertEquals(200, call.status());
    }

    @Test
    void aBearerKeyIsLetThroughWithoutACsrfToken() throws Exception {
        String key = service.create("user-1", "test.user", "", "", List.of()).key();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/search");
        request.addHeader("Authorization", "Bearer " + key);

        Call call = call(request);

        assertEquals(true, call.reached(), "a key cannot be replayed by a third party page");
    }

    @Test
    void aStateChangingCallFromACookieNeedsItsCsrfToken() throws Exception {
        SessionKeyStore.Issued issued = service.create("user-1", "test.user", "", "", List.of());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/ingest");
        request.setCookies(new jakarta.servlet.http.Cookie("tactical_session", issued.key()));

        assertEquals(false, call(request).reached(), "without the token the call stops here");

        MockHttpServletRequest withToken = new MockHttpServletRequest("POST", "/api/ingest");
        withToken.setCookies(new jakarta.servlet.http.Cookie("tactical_session", issued.key()));
        withToken.addHeader("X-CSRF-Token", issued.session().csrf());
        assertTrue(call(withToken).reached());
    }

    @Test
    void theLoginAndHealthEndpointsStayOpen() throws Exception {
        assertEquals(true, call(new MockHttpServletRequest("GET", "/api/session/login")).reached());
        assertEquals(true, call(new MockHttpServletRequest("GET", "/api/session/status")).reached());
        assertEquals(true, call(new MockHttpServletRequest("GET", "/api/health")).reached());
    }

    @Test
    void observeModeLetsEveryCallThroughAndWritesItToTheTrail() throws Exception {
        SessionAuditLog audit = new SessionAuditLog();
        TacticalProperties.Session session = new TacticalProperties.Session(true, "observe",
                Duration.ofMinutes(30), "internal-token", "http://localhost:8081/realms/tactical", "", "",
                "tactical", "tactical-api", "secret", "https://localhost/api/session/callback",
                "tactical_session", List.of("test.user"));
        TacticalProperties props = new TacticalProperties(null, null, null, null, null, null, null, null,
                null, null, session);
        SessionFilter watchful = new SessionFilter(
                new SessionService(store, audit, new KeycloakOidc(props), props));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/cores");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean reached = new AtomicBoolean(false);
        watchful.doFilter(request, response, (req, res) -> reached.set(true));

        assertEquals(true, reached.get(), "observe mode refuses nothing");
        assertEquals(1, audit.list(10, null, "anonymous").size(), "the call is in the trail as anonymous");
    }

    @Test
    void aRevokedSessionIsRefusedWithTheReason() throws Exception {
        SessionKeyStore.Issued issued = service.create("user-1", "test.user", "", "", List.of());
        service.revoke(issued.session().id(), "admin", "left the team");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/cores");
        request.setCookies(new jakarta.servlet.http.Cookie("tactical_session", issued.key()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> { });

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("revoked"));
        assertEquals("/api/session/login", response.getHeader("X-Session-Login"));
    }
}
