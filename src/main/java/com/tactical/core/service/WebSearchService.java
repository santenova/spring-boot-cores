package com.tactical.core.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Web search, with two free providers behind one call.
 *
 * <p>ollama.com's web search is the first: a POST to its own endpoint with a free ollama.com API
 * key, answering titles, urls and a content extract per result. DuckDuckGo is the second and needs
 * nothing at all: its HTML endpoint is posted a query and the result links and snippets are read
 * out of the page.
 *
 * <p>auto - the default - asks ollama.com when a key is configured, and falls back to DuckDuckGo
 * when there is no key, when ollama.com answers nothing, or when it fails. Pinning ollama or
 * duckduckgo for one call keeps the other out of it, so a run can be certain which provider
 * answered.
 */
@Service
public class WebSearchService {

    /** One result: what the page is called, where it is, and the extract the provider gave. */
    public record Result(String title, String url, String snippet) {
    }

    /** One search: the query, the provider that answered, its results, and how it was chosen. */
    public record Answer(String query, String provider, List<Result> results, String note) {
    }

    /** The provider names a call may pin; auto is the configured default. */
    private static final List<String> PROVIDERS = List.of("auto", "ollama", "duckduckgo");

    /** One search may not take longer than this, and connecting may not take longer before it. */
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    /** The ceiling on one call, whatever a request asks for. */
    private static final int MAX_RESULTS = 20;

    /**
     * DuckDuckGo answers a plain browser and nothing else, so the request looks like one. Without a
     * user agent the endpoint answers a challenge page and the search finds nothing.
     */
    private static final String USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";

    /** Where DuckDuckGo's HTML results are: one anchor per result, one per snippet. */
    private static final String DDG_URL = "https://html.duckduckgo.com/html/";
    private static final String DDG_RESULT = "class=\"result__a\"";
    private static final String DDG_SNIPPET = "class=\"result__snippet\"";

    private final HttpClient client;
    private final ObjectMapper mapper;
    private final String provider;
    private final int maxResults;
    private final String ollamaUrl;
    private final String ollamaKey;

    public WebSearchService(ObjectMapper mapper,
                            @Value("${tactical.websearch.provider:auto}") String provider,
                            @Value("${tactical.websearch.max-results:5}") int maxResults,
                            @Value("${tactical.websearch.ollama-url:https://ollama.com/api/web_search}")
                            String ollamaUrl,
                            @Value("${tactical.websearch.ollama-key:}") String ollamaKey) {
        this.mapper = mapper;
        this.client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
        this.provider = provider == null || provider.isBlank() ? "auto" : provider.trim().toLowerCase(Locale.ROOT);
        this.maxResults = maxResults <= 0 ? 5 : Math.min(maxResults, MAX_RESULTS);
        this.ollamaUrl = ollamaUrl == null ? "" : ollamaUrl.trim();
        this.ollamaKey = ollamaKey == null ? "" : ollamaKey.trim();
    }

    /** Which providers exist, which one is tried first, and whether ollama.com has a key yet. */
    public Map<String, Object> providers() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("default", provider);
        out.put("providers", PROVIDERS);
        out.put("ollamaReady", !ollamaKey.isEmpty());
        out.put("ollamaUrl", ollamaUrl);
        out.put("maxResults", maxResults);
        return out;
    }

    /**
     * One search. provider pins a provider for this call and limit caps its results; both fall back
     * to the configured values. auto asks ollama.com first and DuckDuckGo after it, and the answer
     * says which one spoke.
     */
    public Answer search(String query, String requested, Integer limit) {
        String text = query == null ? "" : query.trim();
        if (text.isEmpty()) {
            throw new ApiException(400, "A web search needs a query");
        }
        String chosen = requested == null || requested.isBlank()
                ? provider : requested.trim().toLowerCase(Locale.ROOT);
        if (!PROVIDERS.contains(chosen)) {
            throw new ApiException(400, "A web search provider must be one of "
                    + String.join(", ", PROVIDERS));
        }
        int count = limit == null || limit <= 0 ? maxResults : Math.min(limit, MAX_RESULTS);

        if ("ollama".equals(chosen)) {
            requireKey();
            return new Answer(text, "ollama", ollama(text, count), "answered by ollama.com web search");
        }
        if ("duckduckgo".equals(chosen)) {
            return new Answer(text, "duckduckgo", duckduckgo(text, count), "answered by DuckDuckGo");
        }

        // auto: ollama.com first, DuckDuckGo when it has no key, answers nothing, or fails
        String note;
        if (ollamaKey.isEmpty()) {
            note = "no OLLAMA_WEBSEARCH_KEY is set, so DuckDuckGo answered";
        } else {
            try {
                List<Result> results = ollama(text, count);
                if (!results.isEmpty()) {
                    return new Answer(text, "ollama", results, "answered by ollama.com web search");
                }
                note = "ollama.com web search answered nothing, so DuckDuckGo answered";
            } catch (ApiException error) {
                note = "ollama.com web search failed (" + error.getMessage()
                        + "), so DuckDuckGo answered";
            }
        }
        return new Answer(text, "duckduckgo", duckduckgo(text, count), note);
    }

    /** ollama.com refuses a call without its key, so it is refused here first, with the fix. */
    private void requireKey() {
        if (ollamaKey.isEmpty()) {
            throw new ApiException(400, "The ollama provider needs a key: set OLLAMA_WEBSEARCH_KEY to "
                    + "the API key of a free ollama.com account, or use the duckduckgo provider");
        }
    }

    /** ollama.com's web search: a JSON post in, its results array out. */
    private List<Result> ollama(String query, int limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("max_results", limit);
        String payload;
        try {
            payload = mapper.writeValueAsString(body);
        } catch (JsonProcessingException error) {
            throw new ApiException(500, "The web search request could not be written");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(ollamaUrl))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + ollamaKey)
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        String text = send(request, "ollama.com web search");
        JsonNode root;
        try {
            root = mapper.readTree(text);
        } catch (JsonProcessingException error) {
            throw new ApiException(502, "ollama.com web search answered something that is not JSON");
        }
        List<Result> out = new ArrayList<>();
        JsonNode results = root.path("results");
        if (results.isArray()) {
            for (JsonNode item : results) {
                if (out.size() >= limit) {
                    break;
                }
                String url = item.path("url").asText("");
                String title = item.path("title").asText("");
                String snippet = item.path("content").asText(item.path("snippet").asText(""));
                if (url.isEmpty() && title.isEmpty()) {
                    continue;
                }
                out.add(new Result(title, url, snippet));
            }
        }
        return out;
    }

    /** DuckDuckGo: the query posted as a form, the result anchors read out of the answer. */
    private List<Result> duckduckgo(String query, int limit) {
        String form = "q=" + URLEncoder.encode(query, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(DDG_URL))
                .timeout(TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "text/html")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        String html = send(request, "DuckDuckGo");
        List<String[]> links = anchors(html, DDG_RESULT);
        List<String[]> snippets = anchors(html, DDG_SNIPPET);
        List<Result> out = new ArrayList<>();
        for (int i = 0; i < links.size() && out.size() < limit; i++) {
            String url = target(links.get(i)[0]);
            String title = clean(links.get(i)[1]);
            if (url.isEmpty() || title.isEmpty()) {
                continue;
            }
            String snippet = i < snippets.size() ? clean(snippets.get(i)[1]) : "";
            out.add(new Result(title, url, snippet));
        }
        return out;
    }

    /**
     * The href and the text of every anchor carrying one class marker, in the order they appear.
     * href may sit before or after the marker inside the tag, so the tag is found first.
     */
    private static List<String[]> anchors(String html, String marker) {
        List<String[]> out = new ArrayList<>();
        int at = 0;
        while (at < html.length()) {
            int found = html.indexOf(marker, at);
            if (found < 0) {
                break;
            }
            int tagStart = html.lastIndexOf('<', found);
            int tagEnd = html.indexOf('>', found);
            if (tagStart < 0 || tagEnd < 0) {
                break;
            }
            int hrefAt = html.indexOf("href=\"", tagStart);
            int close = html.indexOf("</a>", tagEnd);
            if (hrefAt < 0 || hrefAt > tagEnd || close < 0) {
                at = tagEnd + 1;
                continue;
            }
            int hrefEnd = html.indexOf('"', hrefAt + 6);
            if (hrefEnd < 0) {
                break;
            }
            out.add(new String[]{html.substring(hrefAt + 6, hrefEnd), html.substring(tagEnd + 1, close)});
            at = close + 4;
        }
        return out;
    }

    /**
     * The address behind one DuckDuckGo href: a result is wrapped in its own redirect, so the uddg
     * parameter is the real target. A plain address is returned as it is.
     */
    private static String target(String href) {
        String value = href == null ? "" : href.trim();
        if (value.startsWith("//")) {
            value = "https:" + value;
        }
        int at = value.indexOf("uddg=");
        if (at < 0) {
            return value;
        }
        String rest = value.substring(at + 5);
        int end = rest.indexOf('&');
        if (end >= 0) {
            rest = rest.substring(0, end);
        }
        return URLDecoder.decode(rest, StandardCharsets.UTF_8);
    }

    /** The text of one anchor without its tags, its entities or its runs of whitespace. */
    private static String clean(String html) {
        String text = html == null ? "" : html;
        text = text.replaceAll("<[^>]*>", " ");
        text = text.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#x27;", "'")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">");
        return text.replaceAll("\\s+", " ").trim();
    }

    /** One request, its body, and a 502 with the provider's name when it does not answer 2xx. */
    private String send(HttpRequest request, String label) {
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException error) {
            throw new ApiException(502, label + " could not be reached: " + error.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ApiException(502, "The " + label + " search was interrupted");
        }
        if (response.statusCode() < 200 || response.statusCode() > 299) {
            throw new ApiException(502, label + " answered " + response.statusCode());
        }
        return response.body() == null ? "" : response.body();
    }
}
