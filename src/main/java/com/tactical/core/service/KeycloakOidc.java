package com.tactical.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.config.TacticalProperties;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * The Keycloak side of the gateway: the login redirect, the code exchange, the userinfo call and
 * the logout URL, plus the short-lived state that ties a callback to the login that started it.
 *
 * <p>Two base URLs are used on purpose. The issuer is the address a browser is sent to, and it is
 * the one the token's iss claim carries. The token and userinfo endpoints default to that issuer but
 * can be pointed at the container name instead, because inside the compose stack localhost is the
 * app container itself.
 */
@Service
public class KeycloakOidc {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final TacticalProperties props;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    /** One login that was started and has not come back yet: where it should land, and when. */
    private record Pending(String next, Instant at) {
    }

    /** Reads the session block of the configuration. */
    public KeycloakOidc(TacticalProperties props) {
        this.props = props;
    }

    private TacticalProperties.Session config() {
        return props.session();
    }

    /** The public issuer, without a trailing slash. */
    public String issuer() {
        String value = config().issuer() == null ? "" : config().issuer();
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    /** Where the browser is sent to log in, with the state that ties the callback to this call. */
    public String authorizeUrl(String state) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("response_type", "code");
        query.put("client_id", config().clientId());
        query.put("redirect_uri", config().redirectUri());
        query.put("scope", "openid profile email");
        query.put("state", state);
        return issuer() + "/protocol/openid-connect/auth?" + form(query);
    }

    /** The logout page of the realm, which ends the Keycloak session as well as ours. */
    public String logoutUrl(String back) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("client_id", config().clientId());
        query.put("post_logout_redirect_uri", back);
        return issuer() + "/protocol/openid-connect/logout?" + form(query);
    }

    /** Exchanges the code of a callback for tokens: the one call that needs the client secret. */
    public Map<String, Object> exchange(String code) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("grant_type", "authorization_code");
        body.put("code", code);
        body.put("redirect_uri", config().redirectUri());
        body.put("client_id", config().clientId());
        body.put("client_secret", config().clientSecret());
        return post(tokenUrl(), body);
    }

    /** The identity behind an access token, read from Keycloak rather than from the token itself. */
    public Map<String, Object> userInfo(String accessToken) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(userinfoUrl()))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + accessToken)
                .GET()
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new ApiException(502, "Keycloak refused the userinfo call: HTTP " + response.statusCode());
            }
            return MAPPER.readValue(response.body(), Map.class);
        } catch (IOException error) {
            throw new ApiException(502, "Keycloak could not be reached at " + userinfoUrl() + ": " + error.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ApiException(502, "The userinfo call was interrupted");
        }
    }

    /** The claims of an id token: read, not verified - the token came straight from Keycloak. */
    public Map<String, Object> idTokenClaims(String idToken) {
        if (idToken == null || idToken.split("\\.").length < 2) {
            return Map.of();
        }
        try {
            String payload = idToken.split("\\.")[1];
            byte[] raw = Base64.getUrlDecoder().decode(payload);
            return MAPPER.readValue(raw, Map.class);
        } catch (IOException | IllegalArgumentException error) {
            return Map.of();
        }
    }

    /** The realm roles of an id token's claims, which is what the admin surface is gated on. */
    @SuppressWarnings("unchecked")
    public List<String> roles(Map<String, Object> claims) {
        List<String> out = new ArrayList<>();
        Object realm = claims == null ? null : claims.get("realm_access");
        if (realm instanceof Map<?, ?> map) {
            Object list = map.get("roles");
            if (list instanceof List<?> values) {
                for (Object value : values) {
                    out.add(String.valueOf(value));
                }
            }
        }
        return out;
    }

    /** Starts a login: the state it returns is the only thing the callback will accept. */
    public String newState(String next) {
        Instant cutoff = Instant.now().minusSeconds(600);
        pending.entrySet().removeIf(entry -> entry.getValue().at().isBefore(cutoff));
        String state = UUID.randomUUID().toString().replace("-", "");
        pending.put(state, new Pending(next == null || next.isBlank() ? "/" : next, Instant.now()));
        return state;
    }

    /** Consumes a state: a callback can be replayed only if it was never seen, and never twice. */
    public String consumeState(String state) {
        if (state == null) {
            return null;
        }
        Pending found = pending.remove(state);
        return found == null ? null : found.next();
    }

    /** Where the token call goes: the configured endpoint, or the issuer's own. */
    private String tokenUrl() {
        String configured = config().tokenUrl();
        return configured == null || configured.isBlank()
                ? issuer() + "/protocol/openid-connect/token" : configured;
    }

    /** Where the userinfo call goes: the configured endpoint, or the issuer's own. */
    private String userinfoUrl() {
        String configured = config().userinfoUrl();
        return configured == null || configured.isBlank()
                ? issuer() + "/protocol/openid-connect/userinfo" : configured;
    }

    /** One form post, answered as a map; anything but a 200 is the realm's own refusal. */
    private Map<String, Object> post(String url, Map<String, String> body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(body)))
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new ApiException(401, "Keycloak refused the code: " + response.body());
            }
            return MAPPER.readValue(response.body(), Map.class);
        } catch (IOException error) {
            throw new ApiException(502, "Keycloak could not be reached at " + url + ": " + error.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ApiException(502, "The token call was interrupted");
        }
    }

    /** Encodes a map as a form body. */
    private static String form(Map<String, String> values) {
        StringBuilder out = new StringBuilder();
        values.forEach((key, value) -> {
            if (out.length() > 0) {
                out.append('&');
            }
            out.append(encode(key)).append('=').append(encode(value));
        });
        return out.toString();
    }

    /** Percent-encodes one value, so a redirect URI survives the trip. */
    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
