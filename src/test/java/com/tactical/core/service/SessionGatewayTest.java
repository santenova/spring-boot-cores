package com.tactical.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tactical.core.api.ApiException;
import com.tactical.core.config.TacticalProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The gateway's own rules, without Keycloak and without a cluster: a key is issued once and stored
 * only as a hash, an expired or revoked session stops working, a logout is safe to repeat, an
 * administrator can revoke another session, and every one of those steps lands in the audit trail.
 */
class SessionGatewayTest {

    private SessionKeyStore store;
    private SessionAuditLog audit;
    private SessionService service;

    @BeforeEach
    void setUp() {
        store = new SessionKeyStore();
        audit = new SessionAuditLog();
        TacticalProperties props = properties(true, Duration.ofMinutes(30));
        service = new SessionService(store, audit, new KeycloakOidc(props), props);
    }

    /** A configuration with the session block the gateway reads, and nothing else it needs. */
    private static TacticalProperties properties(boolean enabled, Duration ttl) {
        TacticalProperties.Session session = new TacticalProperties.Session(enabled, "enforce", ttl,
                "internal-token", "http://localhost:8081/realms/tactical", "", "", "tactical", "tactical-api",
                "secret", "https://localhost/api/session/callback", "tactical_session", List.of("test.user"));
        return new TacticalProperties(null, null, null, null, null, null, null, null, null, null, session);
    }

    @Test
    void issuesAKeyThatIsStoredOnlyAsItsHash() {
        SessionKeyStore.Issued issued = service.create("user-1", "test.user", "test.user@example.com",
                "kc-session-1", List.of("analyst"));

        assertNotNull(issued.key());
        assertFalse(issued.key().isBlank());
        assertNotEquals(issued.key(), issued.session().keyHash(), "the key itself is never stored");
        assertEquals(SessionKeyStore.hash(issued.key()), issued.session().keyHash());
        assertTrue(store.byKey(issued.key()).isPresent());
        assertFalse(issued.session().view().containsKey("keyHash"), "a listing never carries the hash");
    }

    @Test
    void twoSessionsNeverShareAKey() {
        SessionKeyStore.Issued first = service.create("user-1", "test.user", "", "", List.of());
        SessionKeyStore.Issued second = service.create("user-1", "test.user", "", "", List.of());

        assertNotEquals(first.key(), second.key());
        assertNotEquals(first.session().id(), second.session().id());
    }

    @Test
    void allowsTheSessionThatWasJustIssued() {
        SessionKeyStore.Issued issued = service.create("user-1", "test.user", "", "kc-1", List.of());

        SessionService.Result result = service.authenticate(issued.key(), true, "/api/cores");

        assertTrue(result.ok());
        assertEquals("test.user", result.session().username());
        assertTrue(result.viaCookie());
        assertEquals(1, result.session().requests(), "the request is counted on the session");
    }

    @Test
    void refusesAnUnknownKey() {
        SessionService.Result result = service.authenticate("not-a-session", false, "/api/cores");

        assertFalse(result.ok());
        assertNotNull(result.reason());
        assertNull(result.session());
        assertEquals(1L, audit.counts().get("denied"));
    }

    @Test
    void refusesAnExpiredSession() {
        Instant past = Instant.now().minusSeconds(120);
        SessionKeyStore.Issued issued = store.issue("user-1", "test.user", "", "", List.of(), past,
                past.plusSeconds(60));

        SessionService.Result result = service.authenticate(issued.key(), true, "/api/cores");

        assertFalse(result.ok());
        assertTrue(result.reason().toLowerCase().contains("expired"));
        assertEquals(1L, audit.counts().get("expired"));
    }

    @Test
    void logoutIsIdempotentAndStopsTheKey() {
        SessionKeyStore.Issued issued = service.create("user-1", "test.user", "", "kc-1", List.of());

        Map<String, Object> first = service.logout(issued.key(), "/api/session/logout");
        Map<String, Object> second = service.logout(issued.key(), "/api/session/logout");

        assertEquals(true, first.get("loggedOut"));
        assertEquals(true, second.get("alreadyEnded"));
        assertFalse(service.authenticate(issued.key(), true, "/api/cores").ok());
        assertEquals(1L, audit.counts().get("logout"));
    }

    @Test
    void aRevokedSessionIsRefusedAndSaysWhy() {
        SessionKeyStore.Issued issued = service.create("user-1", "test.user", "", "kc-1", List.of());

        service.revoke(issued.session().id(), "admin", "left the team");

        SessionService.Result result = service.authenticate(issued.key(), true, "/api/cores");
        assertFalse(result.ok());
        assertTrue(result.reason().contains("left the team"));
        assertEquals(1L, audit.counts().get("revoked"));
    }

    @Test
    void revokingAnUnknownSessionIsNotFound() {
        ApiException error = assertThrows(ApiException.class, () -> service.revoke("sess_nope", "admin", null));
        assertEquals(404, error.getStatus());
    }

    @Test
    void rotatingReplacesTheKeyAndRetiresTheOldOne() {
        SessionKeyStore.Issued issued = service.create("user-1", "test.user", "", "kc-1", List.of());

        SessionKeyStore.Issued rotated = store.rotate(issued.session());

        assertNotEquals(issued.key(), rotated.key());
        assertFalse(store.byKey(issued.key()).isPresent(), "the retired key no longer resolves");
        assertTrue(store.byKey(rotated.key()).isPresent());
        assertEquals(issued.session().id(), rotated.session().id(), "the same session, a new key");
    }

    @Test
    void theCsrfTokenOfASessionIsItsOwn() {
        SessionKeyStore.Issued first = service.create("user-1", "test.user", "", "", List.of());
        SessionKeyStore.Issued second = service.create("user-1", "test.user", "", "", List.of());

        assertTrue(service.csrfMatches(first.session(), first.session().csrf()));
        assertFalse(service.csrfMatches(first.session(), second.session().csrf()));
        assertFalse(service.csrfMatches(first.session(), null));
    }

    @Test
    void anAdministratorIsRecognisedByRoleOrByName() {
        SessionKeyStore.Issued byName = store.issue("user-1", "test.user", "", "", List.of(), Instant.now(),
                Instant.now().plusSeconds(600));
        SessionKeyStore.Issued byRole = store.issue("user-2", "someone", "", "", List.of("tactical-admin"),
                Instant.now(), Instant.now().plusSeconds(600));
        SessionKeyStore.Issued neither = store.issue("user-3", "other", "", "", List.of("analyst"),
                Instant.now(), Instant.now().plusSeconds(600));

        assertTrue(service.isAdmin(byName.session()));
        assertTrue(service.isAdmin(byRole.session()));
        assertFalse(service.isAdmin(neither.session()));
    }

    @Test
    void theStatusNeverCarriesTheKey() {
        SessionKeyStore.Issued issued = service.create("user-1", "test.user", "", "", List.of());

        Map<String, Object> status = service.status(service.authenticate(issued.key(), true, "/api/cores"));

        assertEquals(true, status.get("authenticated"));
        assertEquals("test.user", status.get("user"));
        assertFalse(status.containsKey("key"));
        assertFalse(status.containsKey("keyHash"));
        assertNotNull(status.get("csrf"));
    }

    @Test
    void everyStepLandsInTheAuditTrail() {
        SessionKeyStore.Issued issued = service.create("user-1", "test.user", "", "kc-1", List.of());
        service.authenticate(issued.key(), true, "/api/cores");
        service.authenticate("bogus", false, "/api/cores");
        service.logout(issued.key(), "/api/session/logout");

        List<Map<String, Object>> entries = audit.list(50, "test.user", null);
        assertFalse(entries.isEmpty());

        List<String> events = audit.list(50, null, null).stream().map(row -> String.valueOf(row.get("event"))).toList();
        assertTrue(events.contains("KEY_ISSUED"));
        assertTrue(events.contains("REQUEST_ALLOWED"));
        assertTrue(events.contains("REQUEST_DENIED"));
        assertTrue(events.contains("LOGOUT"));
        assertEquals(1L, audit.counts().get("issued"));
        assertEquals(1L, audit.counts().get("allowed"));

        String everything = audit.list(200, null, null).toString();
        assertFalse(everything.contains(issued.key()), "a key is never written to the trail");
        assertFalse(everything.contains(issued.session().keyHash()), "nor is its hash");
    }

    @Test
    void theAuditListIsBoundedAndFilterable() {
        for (int i = 0; i < SessionAuditLog.CAPACITY + 50; i++) {
            audit.record("REQUEST_ALLOWED", "allowed", "sess_" + i, "user" + i, "/api/cores", null);
        }
        assertEquals(SessionAuditLog.CAPACITY, audit.size(), "the trail cannot grow without a limit");
        assertTrue(audit.list(5, "user7", null).stream().allMatch(row -> "user7".equals(row.get("user"))));
    }

    @Test
    void sweepingDropsOnlyTheLongExpiredSessions() {
        Instant longAgo = Instant.now().minusSeconds(7200);
        store.issue("user-1", "old", "", "", List.of(), longAgo, longAgo.plusSeconds(60));
        SessionKeyStore.Issued fresh = service.create("user-2", "new", "", "", List.of());

        int removed = store.sweep(Instant.now());

        assertEquals(1, removed);
        assertTrue(store.byId(fresh.session().id()).isPresent());
    }

    @Test
    void theGatewayCanBeSwitchedOff() {
        TacticalProperties props = properties(false, Duration.ofMinutes(30));
        SessionService off = new SessionService(store, audit, new KeycloakOidc(props), props);

        assertFalse(off.enabled());
        assertFalse(off.status(new SessionService.Result(false, null, "off", false)).isEmpty());
    }

    @Test
    void aClaimOfAnIdTokenIsReadWithoutAVerificationCall() {
        KeycloakOidc oidc = new KeycloakOidc(properties(true, Duration.ofMinutes(30)));
        String payload = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"sid\":\"kc-1\",\"preferred_username\":\"test.user\",\"realm_access\":{\"roles\":[\"analyst\",\"tactical-admin\"]}}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String, Object> claims = oidc.idTokenClaims("header." + payload + ".signature");

        assertEquals("kc-1", claims.get("sid"));
        assertTrue(oidc.roles(claims).contains("tactical-admin"));
        assertEquals(Map.of(), oidc.idTokenClaims("not-a-token"));
    }

    @Test
    void aStateCanOnlyBeUsedOnce() {
        KeycloakOidc oidc = new KeycloakOidc(properties(true, Duration.ofMinutes(30)));
        String state = oidc.newState("/api/cores");

        assertEquals("/api/cores", oidc.consumeState(state));
        assertNull(oidc.consumeState(state), "a replayed callback is refused");
        assertNull(oidc.consumeState("never-issued"));
    }
}
