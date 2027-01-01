package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The custom tool registry: a small set of named HTTP requests the API can make on its behalf, so a
 * caller does not have to send the same address and headers every time. A tool is a method, a url, a
 * few headers and a body, and any of them may carry a {{placeholder}} that a run fills from its args.
 *
 * <p>The registry is seeded with five tools, the generic curl request first: its url is {{url}}, so a
 * run passes the address it wants and gets what that address answered. Beside it sit the four the
 * stack ships with - the service's own health, its recent telemetry, the schema-aware Elasticsearch
 * CLI through its HTTP wrapper, and web search. A definition is stored under the slug of its name, so
 * posting the same name again replaces that tool instead of adding a second one, and a seeded tool
 * cannot be deleted - a registry without the curl request has no generic call left.
 */
@Service
public class ToolRegistry {

    /** A run answers with at most this much of the body, so one huge response stays readable. */
    private static final int MAX_BODY = 8000;

    /** How long one run may take, and how long connecting may take before it. */
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /** The verbs a tool may use; anything else is refused rather than guessed at. */
    private static final List<String> METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD");

    /** One tool: the request it makes, and the {{placeholders}} a run fills in. */
    public record Tool(String id, String name, String description, String method, String url,
                       Map<String, String> headers, String body, boolean builtin) {
    }

    /** One definition as it is posted; the id comes from id, or from the slug of name. */
    public record ToolRequest(String id, String name, String description, String method, String url,
                              Map<String, String> headers, String body) {
    }

    /** The values one run fills the {{placeholders}} with; method overrides the tool's verb. */
    public record RunRequest(Map<String, String> args) {
    }

    private final Map<String, Tool> tools = Collections.synchronizedMap(new LinkedHashMap<>());
    private final HttpClient client;

    /** The service's own address, which the two operational tools ask. */
    private final String baseUrl;

    /** The es-cli HTTP wrapper of the compose stack, where the CLI tool runs its command. */
    private final String esCliUrl;

    /**
     * Seeds the registry: the generic curl request first, then the four the stack ships with. The
     * operational tools ask this service itself, so their urls carry no placeholder of their own, and
     * a run of them forwards the caller's own session - nothing is opened up to make them work.
     */
    public ToolRegistry(@Value("${tactical.tools.base-url:http://localhost:8080}") String baseUrl,
                        @Value("${tactical.tools.es-cli-url:http://es-cli-http:8090}") String esCliUrl) {
        this.client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
        this.baseUrl = trimEnd(baseUrl);
        this.esCliUrl = trimEnd(esCliUrl);
        put(new Tool("curl", "Curl request",
                "Send an HTTP request to any address and return what it answered: pass url in args, "
                        + "and method, headers or body when the request needs them",
                "GET", "{{url}}", Map.of(), null, true));
        put(new Tool("service-health", "Service health",
                "Both dependencies and the core count of the running service: no args",
                "GET", this.baseUrl + "/api/health", Map.of(), null, true));
        put(new Tool("recent-telemetry", "Recent telemetry",
                "The newest model calls with their token counts: pass limit to cap how many",
                "GET", this.baseUrl + "/api/telemetry", Map.of(), null, true));
        put(new Tool("es-cli", "es-cli search",
                "Run the schema-aware Elasticsearch CLI: pass its own arguments as args, for example "
                        + "-i _all --list-fields, and read-only flags only",
                "POST", this.esCliUrl + "/run", Map.of("Content-Type", "application/json"),
                "{\"command\": \"{{args}}\"}", true));
        put(new Tool("websearch", "Web search",
                "Search the web and get the results back as titles, urls and snippets: pass query, "
                        + "and provider (ollama or duckduckgo) or limit when the run needs them",
                "POST", this.baseUrl + "/api/websearch", Map.of("Content-Type", "application/json"),
                "{\"query\": \"{{query}}\"}", true));
    }

    /** Every tool, the seeded one first, in the order they were defined. */
    public List<Tool> list() {
        synchronized (tools) {
            return new ArrayList<>(tools.values());
        }
    }

    /** One tool by id, 404 when nothing is stored under it. */
    public Tool get(String id) {
        Tool tool = id == null ? null : tools.get(id);
        if (tool == null) {
            throw new ApiException(404, "Unknown tool: " + id);
        }
        return tool;
    }

    /**
     * Defines or replaces one tool. A name is required, the verb defaults to GET, and the url has to
     * be an http or https address - a tool that could read a local file would be a way around the
     * import's own rule, so file: and every other scheme are refused here as well.
     */
    public Tool save(ToolRequest request) {
        String name = request.name() == null ? "" : request.name().trim();
        String id = request.id() == null ? "" : request.id().trim();
        if (id.isEmpty()) {
            id = slug(name);
        }
        if (id.isEmpty()) {
            throw new ApiException(400, "A tool name or id is required");
        }
        if (name.isEmpty()) {
            name = id;
        }
        String url = request.url() == null ? "" : request.url().trim();
        if (url.isEmpty()) {
            throw new ApiException(400, "A tool needs a url");
        }
        // The seeded curl tool carries {{url}}, which is filled per run, so a placeholder at the
        // head of the address is allowed; anything else has to be a real http address already
        String head = url.startsWith("{{") ? "http://" : url;
        if (!head.startsWith("http://") && !head.startsWith("https://")) {
            throw new ApiException(400, "A tool url must start with http:// or https://");
        }
        String method = request.method() == null || request.method().isBlank()
                ? "GET" : request.method().trim().toUpperCase(Locale.ROOT);
        if (!METHODS.contains(method)) {
            throw new ApiException(400, "A tool method must be one of " + String.join(", ", METHODS));
        }
        Map<String, String> headers = new LinkedHashMap<>();
        if (request.headers() != null) {
            request.headers().forEach((key, value) -> {
                if (key != null && !key.isBlank()) {
                    headers.put(key.trim(), value == null ? "" : value);
                }
            });
        }
        Tool previous = tools.get(id);
        boolean builtin = "curl".equals(id) || (previous != null && previous.builtin());
        Tool tool = new Tool(id, name,
                request.description() == null ? "" : request.description().trim(),
                method, url, headers, request.body(), builtin);
        put(tool);
        return tool;
    }

    /** Removes one tool; the seeded curl tool stays, because the registry is nothing without it. */
    public boolean delete(String id) {
        Tool tool = get(id);
        if (tool.builtin()) {
            throw new ApiException(409, "The seeded tool " + id + " cannot be deleted");
        }
        tools.remove(id);
        return true;
    }

    /**
     * Runs one tool: every {{placeholder}} in its url, headers and body is filled from args, an arg
     * the tool does not name is appended to the url as a query parameter, the request is made, and
     * the answer reports the status, the time it took and the body itself. A placeholder with no
     * value is refused before anything is sent, so a call never goes to an address with {{url}}
     * still in it.
     *
     * <p>forward carries the caller's own credentials - its session cookie or its bearer key - so a
     * seeded tool that asks this service itself passes the same check the caller did. A header the
     * tool already sets itself wins over a forwarded one.
     */
    public Map<String, Object> run(String id, Map<String, String> args, Map<String, String> forward) {
        Tool tool = get(id);
        Map<String, String> values = args == null ? Map.of() : args;
        String url = withQuery(fill(tool.url(), values), tool, values);
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new ApiException(400, "A tool url must start with http:// or https://");
        }
        String method = values.get("method") == null || values.get("method").isBlank()
                ? tool.method() : values.get("method").trim().toUpperCase(Locale.ROOT);
        if (!METHODS.contains(method)) {
            throw new ApiException(400, "A tool method must be one of " + String.join(", ", METHODS));
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT);
        Set<String> named = new HashSet<>();
        for (Map.Entry<String, String> header : tool.headers().entrySet()) {
            builder.header(header.getKey(), fill(header.getValue(), values));
            named.add(header.getKey().toLowerCase(Locale.ROOT));
        }
        if (forward != null) {
            for (Map.Entry<String, String> header : forward.entrySet()) {
                if (header.getKey() != null && !named.contains(header.getKey().toLowerCase(Locale.ROOT))) {
                    builder.header(header.getKey(), header.getValue());
                }
            }
        }
        String body = tool.body() == null ? null : fill(tool.body(), values);
        builder.method(method, body == null || body.isEmpty()
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));

        long started = System.currentTimeMillis();
        HttpResponse<String> response;
        try {
            response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException error) {
            throw new ApiException(502, "The tool could not reach " + url + ": " + error.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ApiException(502, "The tool run was interrupted");
        }
        String text = response.body() == null ? "" : response.body();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("name", tool.name());
        out.put("method", method);
        out.put("url", url);
        out.put("status", response.statusCode());
        out.put("ok", response.statusCode() >= 200 && response.statusCode() < 300);
        out.put("ms", System.currentTimeMillis() - started);
        out.put("contentType", response.headers().firstValue("content-type").orElse(""));
        out.put("body", text.length() > MAX_BODY ? text.substring(0, MAX_BODY) : text);
        out.put("truncated", text.length() > MAX_BODY);
        return out;
    }

    /** Stores one tool under its id, keeping the seeded one at the head of the list. */
    private void put(Tool tool) {
        tools.put(tool.id(), tool);
    }

    /**
     * The url with every arg the tool does not name in a placeholder appended as a query parameter,
     * which is how a seeded tool takes an optional value - the telemetry tool's limit, for one -
     * without declaring it. method is the run's own override and never becomes a parameter.
     */
    private static String withQuery(String url, Tool tool, Map<String, String> values) {
        StringBuilder out = new StringBuilder(url);
        char joiner = url.contains("?") ? '&' : '?';
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank() || "method".equalsIgnoreCase(key) || names(tool, key)) {
                continue;
            }
            out.append(joiner)
                    .append(URLEncoder.encode(key, StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(),
                            StandardCharsets.UTF_8));
            joiner = '&';
        }
        return out.toString();
    }

    /** Whether the tool itself names this key as a placeholder in its url, headers or body. */
    private static boolean names(Tool tool, String key) {
        String placeholder = "{{" + key + "}}";
        if (tool.url().contains(placeholder) || (tool.body() != null && tool.body().contains(placeholder))) {
            return true;
        }
        return tool.headers().values().stream()
                .anyMatch(value -> value != null && value.contains(placeholder));
    }

    /** The url without a trailing slash, so a path appended to it never doubles one. */
    private static String trimEnd(String url) {
        String out = url == null ? "" : url.trim();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    /** The text with every {{key}} in args filled in, and 400 when one was left without a value. */
    private static String fill(String template, Map<String, String> values) {
        if (template == null) {
            return null;
        }
        String out = template;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (entry.getKey() != null) {
                out = out.replace("{{" + entry.getKey() + "}}", entry.getValue() == null ? "" : entry.getValue());
            }
        }
        if (out.contains("{{")) {
            throw new ApiException(400, "A placeholder in the tool has no value: pass it in args");
        }
        return out;
    }

    /** The id of a tool: its name lowercased, with every run of punctuation as one hyphen. */
    private static String slug(String name) {
        StringBuilder out = new StringBuilder();
        for (char c : name.toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                out.append(c);
            } else if (out.length() > 0 && out.charAt(out.length() - 1) != '-') {
                out.append('-');
            }
        }
        String id = out.toString();
        while (id.endsWith("-")) {
            id = id.substring(0, id.length() - 1);
        }
        return id;
    }
}
