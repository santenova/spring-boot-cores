package com.tactical.core.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * Where a session lives: the record itself, and the one-way hash of the key issued for it. The key
 * is generated once, returned once and never stored - only its SHA-256 digest is kept - so a dump
 * of this store cannot be replayed against the gateway, and an audit entry can never carry it.
 */
@Service
public class SessionKeyStore {

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, String> byHash = new ConcurrentHashMap<>();

    /** One session, immutable: an update replaces the record instead of mutating it. */
    public record Session(String id, String keyId, String keyHash, String userId, String username,
                          String email, String keycloakSessionId, List<String> roles, String csrf,
                          Instant issuedAt, Instant expiresAt, Instant lastSeen, long requests,
                          boolean revoked, Instant revokedAt, String revokedReason) {

        /** Whether the session may still carry a request: neither revoked nor past its expiry. */
        public boolean active(Instant now) {
            return !revoked && expiresAt.isAfter(now);
        }

        /** The same session with one more request on it, stamped with the second it arrived. */
        public Session seen(Instant now) {
            return new Session(id, keyId, keyHash, userId, username, email, keycloakSessionId, roles,
                    csrf, issuedAt, expiresAt, now, requests + 1, revoked, revokedAt, revokedReason);
        }

        /** The same session, revoked: the reason and the second are kept for the audit trail. */
        public Session revoked(Instant now, String reason) {
            return new Session(id, keyId, keyHash, userId, username, email, keycloakSessionId, roles,
                    csrf, issuedAt, expiresAt, lastSeen, requests, true, now, reason);
        }

        /** What a caller may see: everything but the key hash. */
        public Map<String, Object> view() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            out.put("keyId", keyId);
            out.put("user", username);
            out.put("userId", userId);
            out.put("email", email);
            out.put("keycloakSessionId", keycloakSessionId);
            out.put("roles", roles);
            out.put("issuedAt", issuedAt.toString());
            out.put("expiresAt", expiresAt.toString());
            out.put("lastSeen", lastSeen == null ? null : lastSeen.toString());
            out.put("requests", requests);
            out.put("revoked", revoked);
            out.put("revokedAt", revokedAt == null ? null : revokedAt.toString());
            out.put("revokedReason", revokedReason);
            return out;
        }
    }

    /** A session together with the key it was issued with: the one moment that key is readable. */
    public record Issued(Session session, String key) {
    }

    /** Creates a session and its key: 32 random bytes, base64url, hashed before it is stored. */
    public Issued issue(String userId, String username, String email, String keycloakSessionId,
                        List<String> roles, Instant issuedAt, Instant expiresAt) {
        String secret = randomToken(32);
        String id = "sess_" + randomToken(9);
        String keyId = "sk_" + randomToken(6);
        Session session = new Session(id, keyId, hash(secret), userId, username, email, keycloakSessionId,
                roles == null ? List.of() : List.copyOf(roles), randomToken(18), issuedAt, expiresAt,
                issuedAt, 0, false, null, null);
        sessions.put(id, session);
        byHash.put(session.keyHash(), id);
        return new Issued(session, secret);
    }

    /** Replaces the key of a session, so a leaked one stops working the moment it is rotated. */
    public Issued rotate(Session session) {
        byHash.remove(session.keyHash());
        String secret = randomToken(32);
        String keyId = "sk_" + randomToken(6);
        Session next = new Session(session.id(), keyId, hash(secret), session.userId(), session.username(),
                session.email(), session.keycloakSessionId(), session.roles(), session.csrf(),
                session.issuedAt(), session.expiresAt(), Instant.now(), session.requests(),
                session.revoked(), session.revokedAt(), session.revokedReason());
        sessions.put(next.id(), next);
        byHash.put(next.keyHash(), next.id());
        return new Issued(next, secret);
    }

    /** One session by its id, empty when it was never issued or has been swept. */
    public Optional<Session> byId(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(sessions.get(id));
    }

    /** The session a presented key belongs to, found by its hash: the key itself is never stored. */
    public Optional<Session> byKey(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        String id = byHash.get(hash(key));
        return id == null ? Optional.empty() : Optional.ofNullable(sessions.get(id));
    }

    /** Records one request against a session; the expiry is never extended by traffic. */
    public Session touch(Session session) {
        Session next = session.seen(Instant.now());
        sessions.replace(session.id(), session, next);
        return next;
    }

    /** Revokes one session: idempotent, so a second logout succeeds with the same record. */
    public Session revoke(Session session, String reason) {
        if (session.revoked()) {
            return session;
        }
        Session next = session.revoked(Instant.now(), reason);
        sessions.replace(session.id(), session, next);
        return next;
    }

    /** Every session, newest first. */
    public List<Session> list() {
        List<Session> all = new ArrayList<>(sessions.values());
        all.sort(Comparator.comparing(Session::issuedAt).reversed());
        return all;
    }

    /** Drops the sessions that expired more than an hour ago, so the store cannot grow forever. */
    public int sweep(Instant now) {
        int removed = 0;
        for (Session session : list()) {
            if (!session.expiresAt().isAfter(now.minusSeconds(3600))) {
                sessions.remove(session.id());
                byHash.remove(session.keyHash());
                removed++;
            }
        }
        return removed;
    }

    /** URL-safe random text, so a key can be pasted into a header or a cookie unchanged. */
    public String randomToken(int bytes) {
        byte[] raw = new byte[bytes];
        random.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    /** SHA-256 of the key, hex: what is stored instead of the key itself. */
    public static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                out.append(String.format("%02x", b));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is not available", error);
        }
    }
}
