package com.tactical.core.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Every tunable of the port. Records bind by canonical constructor, so a missing key fails
 * fast at startup instead of quietly defaulting to zero.
 */
@ConfigurationProperties(prefix = "tactical")
public record TacticalProperties(Ollama ollama, Llm llm, Elastic elastic, Search search, Rag rag,
                                 Personas personas, Ingest ingest, S3 s3, Security security,
                                 Budget budget, Session session) {

    /** The model host: OpenAI-compatible base URL, bearer token, both model names and timeouts. */
    public record Ollama(String baseUrl, String apiKey, String chatModel, String embeddingModel,
                         Duration connectTimeout, Duration readTimeout) {
    }

    /** The LLM endpoint index: the id every model call goes to, and the hosts it can switch to. */
    public record Llm(String active, List<LlmEndpoint> endpoints) {
    }

    /**
     * One LLM host in that index: an id, a label, its base URL, its token, its two models, and
     * whether it is the active host - the entry marked active becomes the one every model call
     * goes to, so the localhost entry ships active and every other host ships inactive.
     */
    public record LlmEndpoint(String id, String label, String baseUrl, String apiKey, String chatModel,
                              String embeddingModel, boolean insecure, boolean active) {
    }

    /** Which endpoint below is used, and the prefix every core index is named with. */
    public record Elastic(String active, String indexPrefix, List<Endpoint> endpoints) {
    }

    /** One cluster: a label to select it by, its URL and its optional basic auth credentials. */
    public record Endpoint(String label, String url, String username, String password) {
    }

    /** Retrieval tuning: the default and maximum k, the wide net and the fusion constant. */
    public record Search(int defaultTopK, int maxTopK, int wideNetLimit, int rrfK, int numCandidatesFactor) {
    }

    /** Synthesis tuning: how many sources, how many characters of each, how many sentences. */
    public record Rag(int sourceLimit, int maxCharsPerSource, int maxSentences) {
    }

    /** sampleFile is a classpath: or filesystem path; defaultPersona may be empty. */
    public record Personas(String sampleFile, boolean autoImport, String defaultPersona) {
    }

    /**
     * API access: whether a key is required at all, how many calls one key may make a minute
     * (zero is no limit), and the header a key travels in.
     */
    public record Security(boolean enabled, int rateLimitPerMinute, String header) {
    }

    /** What the active endpoint may spend a day, and what happens when the cap is reached. */
    public record Budget(String mode, long dailyTokens) {
    }

    /**
     * The session gateway: whether a Keycloak login is required at all, whether it enforces that or
     * only observes, how long a session lasts, the token nginx presents at the internal check, the
     * realm and client the login uses, the public issuer a browser is sent to, the internal token
     * and userinfo endpoints, the callback address, the cookie name, and the names allowed to review
     * and revoke sessions.
     */
    public record Session(boolean enabled, String mode, Duration ttl, String internalToken, String issuer,
                          String tokenUrl, String userinfoUrl, String realm, String clientId,
                          String clientSecret, String redirectUri, String cookieName, List<String> admins) {
    }

    /**
     * auto carries the scheduled re-ingestion switch, batchSize the records per bulk request, and
     * embedConcurrency how many embedding calls of one batch may be in flight at once.
     */
    public record Ingest(Auto auto, int batchSize, int embedConcurrency) {

        /** The timer: on or off, the core it rebuilds, whether it embeds, and its topics. */
        public record Auto(boolean enabled, String coreName, boolean embed, List<String> queries) {
        }
    }

    /**
     * Multi-tenant S3 imports: the profile a request lands on when it names none, how many
     * objects one call may take, and the profiles themselves - one per tenant and bucket.
     */
    public record S3(String defaultProfile, int maxObjects, List<Profile> profiles) {

        /** One tenant's bucket: the micro id its indices are named with, and how to read it. */
        public record Profile(String id, String tenant, String endpoint, String region, String accessKey,
                              String secretKey, String bucket, String prefix, boolean pathStyle) {
        }
    }
}
