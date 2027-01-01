package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.config.ModelSettings;
import com.tactical.core.config.TacticalProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.springframework.stereotype.Component;

/**
 * Every call to the model host goes through here, on the OpenAI-compatible surface:
 * GET /v1/models, POST /v1/embeddings, POST /v1/chat/completions. Pointing the base URL at
 * another OpenAI-style host is the only change needed to switch providers.
 */
@Component
public class OllamaClient {

    /** One streamed completion: the whole text it produced and the token count it reported. */
    public record ChatStream(String text, int tokens) {
    }

    private final TacticalProperties props;
    private final LlmEndpoints endpoints;
    private final ObjectMapper mapper;
    private final TokenUsage usage;
    private final BudgetGuard budget;
    private final ModelSettings settings;
    private final HttpClient http;
    /** Built on the first call to an endpoint marked insecure, then reused. */
    private HttpClient trusting;

    /** Builds the client with the configured connect timeout, the endpoint index and the day's cap. */
    public OllamaClient(TacticalProperties props, LlmEndpoints endpoints, ObjectMapper mapper,
                        TokenUsage usage, BudgetGuard budget, ModelSettings settings) {
        this.props = props;
        this.endpoints = endpoints;
        this.mapper = mapper;
        this.usage = usage;
        this.budget = budget;
        this.settings = settings;
        Duration connect = props.ollama().connectTimeout() == null
                ? Duration.ofSeconds(5)
                : props.ollama().connectTimeout();
        this.http = HttpClient.newBuilder().connectTimeout(connect).build();
    }

    /**
     * The client an endpoint is reached with. A host whose certificate is self-signed - the local
     * nginx proxy of the compose stack - gets one that accepts that certificate; every other host
     * keeps the default client, so a public provider is still verified.
     */
    private HttpClient client(LlmEndpoints.LlmEndpoint endpoint) {
        if (!endpoint.insecure()) {
            return http;
        }
        HttpClient trustingClient = trusting;
        if (trustingClient == null) {
            synchronized (this) {
                if (trusting == null) {
                    trusting = trustingClient();
                }
                trustingClient = trusting;
            }
        }
        return trustingClient;
    }

    /** A client that trusts any certificate, for the local self-signed proxy only. */
    private HttpClient trustingClient() {
        TrustManager[] trust = {new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }};
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trust, new SecureRandom());
            Duration connect = props.ollama().connectTimeout() == null
                    ? Duration.ofSeconds(5)
                    : props.ollama().connectTimeout();
            return HttpClient.newBuilder().connectTimeout(connect).sslContext(context).build();
        } catch (GeneralSecurityException error) {
            throw new ApiException(500, "Could not build a TLS context for a self-signed endpoint: "
                    + error.getMessage());
        }
    }

    /** Base URL of the active endpoint, without a trailing slash. */
    private String base() {
        return endpoints.active().baseUrl().replaceAll("/+$", "");
    }

    /** Base URL of the active endpoint, for the health probe to report. */
    public String baseUrl() {
        return base();
    }

    /** Per-request timeout, generous by default because a local model can be slow. */
    private Duration readTimeout() {
        return props.ollama().readTimeout() == null ? Duration.ofSeconds(180) : props.ollama().readTimeout();
    }

    /** A request builder with the JSON accept header and the bearer token already set. */
    private HttpRequest.Builder request(String path) {
        return request(endpoints.active(), path);
    }

    /** The same builder for a named endpoint, so a call can reach a host that is not active. */
    private HttpRequest.Builder request(LlmEndpoints.LlmEndpoint endpoint, String path) {
        HttpRequest.Builder builder = HttpRequest
                .newBuilder(URI.create(endpoint.baseUrl().replaceAll("/+$", "") + path))
                .timeout(readTimeout())
                .header("Accept", "application/json");
        String key = endpoint.apiKey();
        if (key != null && !key.isBlank()) {
            builder.header("Authorization", "Bearer " + key);
        }
        return builder;
    }

    /** The chat model the active endpoint serves, used by a call that names none. */
    public String chatModel() {
        return endpoints.active().chatModel();
    }

    /** Model ids the host serves, read from the OpenAI models endpoint. */
    public List<String> listModels() {
        return modelNames(send("GET", "/models", null));
    }

    /** Model ids one named endpoint serves, whoever is active: the benchmark reads each host. */
    public List<String> listModels(LlmEndpoints.LlmEndpoint endpoint) {
        return modelNames(send(endpoint, "GET", "/models", null));
    }

    /** The ids of a models answer, in the order the host listed them. */
    private static List<String> modelNames(JsonNode json) {
        List<String> names = new ArrayList<>();
        for (JsonNode item : json.path("data")) {
            String id = item.path("id").asText("");
            if (!id.isBlank()) {
                names.add(id);
            }
        }
        return names;
    }

    /** One vector for one text; a missing vector is an error, not an empty result. */
    public double[] embed(String text) {
        budget.check();
        String model = endpoints.active().embeddingModel();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("input", text);
        long started = System.nanoTime();
        JsonNode json = send("POST", "/embeddings", body);
        JsonNode vector = json.path("data").path(0).path("embedding");
        if (!vector.isArray() || vector.isEmpty()) {
            throw new ApiException(502, "The embedding host returned no vector - is "
                    + model + " pulled?");
        }
        LlmEndpoints.LlmEndpoint active = endpoints.active();
        usage.record("embed", active.id(), model, text,
                tokens(json, "prompt_tokens", text),
                0, (System.nanoTime() - started) / 1_000_000L);
        double[] values = new double[vector.size()];
        for (int i = 0; i < vector.size(); i++) {
            values[i] = vector.get(i).asDouble();
        }
        return values;
    }

    /**
     * One vector from a named endpoint and model, whatever is active: the embedding benchmark
     * compares the hosts of the index, so it must be able to call the ones that are not active.
     */
    public double[] embed(String text, LlmEndpoints.LlmEndpoint endpoint, String model) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("input", text);
        long started = System.nanoTime();
        JsonNode json = send(endpoint, "POST", "/embeddings", body);
        JsonNode vector = json.path("data").path(0).path("embedding");
        if (!vector.isArray() || vector.isEmpty()) {
            throw new ApiException(502, "The host returned no vector for " + model + " - is it pulled?");
        }
        usage.record("embed", endpoint.id(), model, text,
                tokens(json, "prompt_tokens", text),
                0, (System.nanoTime() - started) / 1_000_000L);
        double[] values = new double[vector.size()];
        for (int i = 0; i < vector.size(); i++) {
            values[i] = vector.get(i).asDouble();
        }
        return values;
    }

    /**
     * The sampling settings of this call, written into the body it is building: temperature, top-p
     * and the token ceiling, from the environment or from the request's own three headers.
     */
    private void sampling(Map<String, Object> body) {
        ModelSettings.Sampling sampling = settings.current();
        body.put("temperature", sampling.temperature());
        body.put("top_p", sampling.topP());
        body.put("max_tokens", sampling.maxTokens());
    }

    /** One non-streaming completion; jsonMode asks the host to answer with a JSON object. */
    public String chat(List<Map<String, String>> messages, String model, boolean jsonMode) {
        budget.check();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", false);
        sampling(body);
        if (jsonMode) {
            body.put("response_format", Map.of("type", "json_object"));
        }
        long started = System.nanoTime();
        JsonNode json = send("POST", "/chat/completions", body);
        String content = json.path("choices").path(0).path("message").path("content").asText("");
        LlmEndpoints.LlmEndpoint active = endpoints.active();
        usage.record("chat", active.id(), model, userPrompt(messages),
                tokens(json, "prompt_tokens", promptText(messages)),
                tokens(json, "completion_tokens", content),
                (System.nanoTime() - started) / 1_000_000L);
        if (content.isBlank()) {
            throw new ApiException(502, "The model returned an empty answer");
        }
        return content;
    }

    /**
     * One completion from a named endpoint and model, whatever is active: the speed test pings the
     * hosts of the index, so it must be able to reach the ones that are not active. The budget of
     * the active endpoint is not charged, exactly as with a named-endpoint embedding.
     */
    public String chat(List<Map<String, String>> messages, LlmEndpoints.LlmEndpoint endpoint, String model) {
        return complete(endpoint, model, messages, "chat", false);
    }

    /**
     * The same call with jsonMode, for a turn pinned to one host: the persona network answers every
     * phase of a turn - its plan, its steps and its merge - on the host the turn chose, so a slow
     * host is never reached just because it happens to be the active one.
     */
    public String chat(List<Map<String, String>> messages, LlmEndpoints.LlmEndpoint endpoint, String model,
                       boolean jsonMode) {
        return complete(endpoint, model, messages, "chat", jsonMode);
    }

    /**
     * One call of a persona-network turn, recorded under its own operation so the usage log reports
     * what the network costs apart from a single chat: the plan, each step, the merge and the
     * summaries all arrive here, on the host the turn chose.
     */
    public String network(List<Map<String, String>> messages, LlmEndpoints.LlmEndpoint endpoint,
                          String model, boolean jsonMode) {
        return complete(endpoint, model, messages, "network", jsonMode);
    }

    /**
     * One ping on a named endpoint, recorded as its own operation: the speed test's own probes stay
     * out of the chat timings its ranking is checked against, so a host is never scored on the
     * pings it just answered.
     */
    public String ping(LlmEndpoints.LlmEndpoint endpoint, String model, String probe) {
        return complete(endpoint, model, List.of(Map.of("role", "user", "content", probe)), "ping", false);
    }

    /** One non-streaming completion on a named endpoint, recorded under the operation given. */
    private String complete(LlmEndpoints.LlmEndpoint endpoint, String model,
                            List<Map<String, String>> messages, String operation, boolean jsonMode) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", false);
        sampling(body);
        if (jsonMode) {
            body.put("response_format", Map.of("type", "json_object"));
        }
        long started = System.nanoTime();
        JsonNode json = send(endpoint, "POST", "/chat/completions", body);
        String content = json.path("choices").path(0).path("message").path("content").asText("");
        usage.record(operation, endpoint.id(), model, userPrompt(messages),
                tokens(json, "prompt_tokens", promptText(messages)),
                tokens(json, "completion_tokens", content),
                (System.nanoTime() - started) / 1_000_000L);
        if (content.isBlank()) {
            throw new ApiException(502, "The model returned an empty answer");
        }
        return content;
    }

    /**
     * Reads the SSE stream the host writes and hands every content delta to the consumer the
     * moment it arrives, so a caller can forward it to a browser without buffering the answer.
     */
    public ChatStream streamChat(List<Map<String, String>> messages, String model, Consumer<String> onDelta) {
        budget.check();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", true);
        sampling(body);
        // the host reports the token counts of a streamed answer only when asked for them
        body.put("stream_options", Map.of("include_usage", true));
        long started = System.nanoTime();
        HttpRequest request = request("/chat/completions")
                .header("Accept", "text/event-stream")
                .header("Content-Type", "application/json")
                .timeout(Duration.ofMinutes(10))
                .POST(HttpRequest.BodyPublishers.ofString(write(body), StandardCharsets.UTF_8))
                .build();

        StringBuilder answer = new StringBuilder();
        AtomicInteger tokens = new AtomicInteger();
        AtomicInteger promptTokens = new AtomicInteger();
        try {
            HttpResponse<Stream<String>> response = client(endpoints.active())
                    .send(request, HttpResponse.BodyHandlers.ofLines());
            if (response.statusCode() >= 300) {
                throw new ApiException(response.statusCode(),
                        "The model host refused the stream (HTTP " + response.statusCode() + ")");
            }
            try (Stream<String> lines = response.body()) {
                Iterator<String> iterator = lines.iterator();
                while (iterator.hasNext()) {
                    String line = iterator.next().trim();
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String data = line.substring(5).trim();
                    if (data.isEmpty() || "[DONE]".equals(data)) {
                        continue;
                    }
                    JsonNode chunk = mapper.readTree(data);
                    String delta = chunk.path("choices").path(0).path("delta").path("content").asText("");
                    if (!delta.isEmpty()) {
                        answer.append(delta);
                        onDelta.accept(delta);
                    }
                    int reported = chunk.path("usage").path("completion_tokens").asInt(0);
                    if (reported > 0) {
                        tokens.set(reported);
                    }
                    int promptReported = chunk.path("usage").path("prompt_tokens").asInt(0);
                    if (promptReported > 0) {
                        promptTokens.set(promptReported);
                    }
                }
            }
        } catch (IOException error) {
            throw new ApiException(502, "The model stream failed: " + error.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ApiException(502, "The model stream was interrupted");
        }
        String text = answer.toString();
        // a stream that carried no usage object is counted from the text, never written as zero
        int count = tokens.get() > 0 ? tokens.get() : estimate(text);
        int promptCount = promptTokens.get() > 0 ? promptTokens.get() : estimate(promptText(messages));
        LlmEndpoints.LlmEndpoint active = endpoints.active();
        usage.record("chat.stream", active.id(), model, userPrompt(messages), promptCount, count,
                (System.nanoTime() - started) / 1_000_000L);
        return new ChatStream(text, count);
    }

    /**
     * The count a host reported, or an estimate from the text when it reported none: roughly four
     * characters to a token. Some hosts answer a call without a usage object, and the zero that was
     * written instead made the log, the budget and the telemetry show a call that cost nothing.
     */
    private static int tokens(JsonNode json, String field, String text) {
        int reported = json == null ? 0 : json.path("usage").path(field).asInt(0);
        return reported > 0 ? reported : estimate(text);
    }

    /** Roughly four characters to a token, and at least one for anything that was said at all. */
    private static int estimate(String text) {
        return text == null || text.isBlank() ? 0 : Math.max(1, text.length() / 4);
    }

    /** The whole message list as one text, for the prompt count of a host that reported none. */
    private static String promptText(List<Map<String, String>> messages) {
        StringBuilder text = new StringBuilder();
        for (Map<String, String> message : messages) {
            text.append(message.get("content")).append('\n');
        }
        return text.toString();
    }

    /** The user's own words of a message list: the last user turn is what the call was asked. */
    private static String userPrompt(List<Map<String, String>> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, String> message = messages.get(i);
            if ("user".equals(message.get("role"))) {
                return message.get("content");
            }
        }
        return "";
    }

    /** The shared non-streaming path: status check, readable failure, parsed body. */
    private JsonNode send(String method, String path, Object body) {
        return send(endpoints.active(), method, path, body);
    }

    /** The same path against a named endpoint, for the calls that compare hosts. */
    private JsonNode send(LlmEndpoints.LlmEndpoint endpoint, String method, String path, Object body) {
        HttpRequest.Builder builder = request(endpoint, path)
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(write(body), StandardCharsets.UTF_8));
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        try {
            HttpResponse<String> response = client(endpoint)
                    .send(builder.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode json = response.body() == null || response.body().isBlank()
                    ? null
                    : mapper.readTree(response.body());
            if (response.statusCode() >= 300) {
                String reason = json == null ? "" : json.path("error").path("message").asText("");
                throw new ApiException(response.statusCode(), "Model host HTTP " + response.statusCode()
                        + (reason.isBlank() ? "" : " - " + reason));
            }
            if (json == null) {
                throw new ApiException(502, "The model host returned an empty body");
            }
            return json;
        } catch (IOException error) {
            throw new ApiException(502, "Model host unreachable at " + endpoint.baseUrl() + ": "
                    + error.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ApiException(502, "The model call was interrupted");
        }
    }

    /** Serialises a request body once, with one readable failure if it cannot be written. */
    private String write(Object body) {
        try {
            return mapper.writeValueAsString(body);
        } catch (IOException error) {
            throw new ApiException(500, "Could not serialise the request body");
        }
    }
}
