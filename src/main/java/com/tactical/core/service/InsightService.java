package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.Keyword;
import com.tactical.core.api.Dtos.KeywordRequest;
import com.tactical.core.api.Dtos.KeywordResult;
import com.tactical.core.api.Dtos.SearchHit;
import com.tactical.core.api.Dtos.SummaryRequest;
import com.tactical.core.api.Dtos.SummaryResult;
import com.tactical.core.config.TacticalProperties;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * The two AI passes that sit beside search: a plain summary of what the current hits say, and
 * the keywords a researcher would reach for next but which the findings never carry. Both read
 * only the titles and snippets already in the hits, so neither touches the cluster.
 */
@Service
public class InsightService {

    /** A summary reads this many hits at most - more adds length, not signal. */
    private static final int MAX_RESULTS = 40;
    private static final int MAX_KEYWORDS = 20;
    private static final int MAX_TITLE_LINES = 8;
    private static final int SNIPPET_CHARS = 400;

    /** Filler that would return nothing useful if it were searched on its own. */
    private static final Set<String> GENERIC = Set.of(
            "information", "overview", "introduction", "example", "examples", "general", "various",
            "different", "important", "related", "details", "more", "other", "others", "concept",
            "concepts", "system", "systems", "process", "processes", "thing", "things");

    private final OllamaClient ollama;
    private final ObjectMapper mapper;
    private final TacticalProperties props;

    /** Wires the model client and the configured chat model. */
    public InsightService(OllamaClient ollama, ObjectMapper mapper, TacticalProperties props) {
        this.ollama = ollama;
        this.mapper = mapper;
        this.props = props;
    }

    /**
     * What the hits add up to: the findings grouped into themes, then one line on what the set
     * does not cover. No citations and no numbering - the cited answer is /api/rag/synthesize.
     */
    public SummaryResult summarize(SummaryRequest request) {
        String query = request.query() == null ? "" : request.query().trim();
        if (query.isEmpty()) {
            throw new ApiException(400, "A query is required");
        }
        if (request.hits() == null || request.hits().isEmpty()) {
            throw new ApiException(400, "At least one search hit is required");
        }
        int limit = request.limit() == null ? MAX_RESULTS : Math.min(Math.max(request.limit(), 1), MAX_RESULTS);
        List<SearchHit> hits = request.hits().subList(0, Math.min(limit, request.hits().size()));

        StringBuilder results = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            SearchHit hit = hits.get(i);
            results.append(i + 1).append(". ").append(title(hit));
            String snippet = snippet(hit);
            if (!snippet.isEmpty()) {
                results.append(" - ").append(snippet);
            }
            results.append('\n');
        }
        String prompt = "Summarise what these " + hits.size() + " search results say about \"" + query + "\".\n"
                + "Group the findings into 2-4 short themes, then close with one line on what the set does not cover.\n"
                + "Plain prose, no citations, no numbering, at most 8 sentences.\n\nRESULTS:\n" + results;
        String model = model(request.model());
        long started = System.currentTimeMillis();
        String summary = ollama.chat(user(prompt), model, false).trim();
        return new SummaryResult(summary, model, hits.size(), System.currentTimeMillis() - started);
    }

    /**
     * The next keywords: the neighbouring field, the named methods, the actors or consequences
     * the current findings never mention. Anything already carried, generic or unsearchable is
     * dropped, so every term returned can be sent straight back to /api/search.
     */
    public KeywordResult related(KeywordRequest request) {
        String query = request.query() == null ? "" : request.query().trim();
        if (query.isEmpty()) {
            throw new ApiException(400, "A query is required");
        }
        int limit = request.limit() == null ? 10 : Math.min(Math.max(request.limit(), 1), MAX_KEYWORDS);
        Set<String> seen = new LinkedHashSet<>();
        if (request.known() != null) {
            for (String known : request.known()) {
                String term = known == null ? "" : known.trim().toLowerCase(Locale.ROOT);
                if (!term.isEmpty()) {
                    seen.add(term);
                }
            }
        }
        StringBuilder titles = new StringBuilder();
        if (request.hits() != null) {
            for (int i = 0; i < Math.min(request.hits().size(), MAX_TITLE_LINES); i++) {
                titles.append("- ").append(title(request.hits().get(i))).append('\n');
            }
        }
        if (titles.length() == 0) {
            titles.append("- none\n");
        }
        List<String> carried = new ArrayList<>(seen);
        String known = carried.isEmpty() ? "none" : String.join(", ", carried.subList(0, Math.min(40, carried.size())));

        String prompt = "SEARCH: \"" + query + "\"\n\n"
                + "DOCUMENTS ALREADY FOUND\n" + titles + "\n"
                + "TERMS THOSE DOCUMENTS ALREADY CARRY: " + known + "\n\n"
                + "Name " + limit + " search keywords a researcher would logically reach for next from \"" + query
                + "\" but which the list above does not contain: the neighbouring field, the named methods or standards, the systems, actors, artefacts, causes or consequences the current findings never mention.\n"
                + "Rules:\n"
                + "- one to three words, lowercase, plain text, no punctuation or quotes\n"
                + "- nothing that repeats a term already listed\n"
                + "- no generic words (information, overview, system)\n"
                + "- each must be a term that would actually return documents\n\n"
                + "Return {\"keywords\":[{\"term\":\"...\",\"why\":\"max 8 words\"}]}. No prose.";
        String model = model(request.model());
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", "You map how topics connect. You answer with JSON only, never prose."));
        messages.add(Map.of("role", "user", "content", prompt));
        String raw = ollama.chat(messages, model, true);

        JsonNode parsed = readJson(raw);
        List<Keyword> keywords = new ArrayList<>();
        if (parsed != null) {
            for (JsonNode row : parsed.path("keywords")) {
                String term = cleanTerm(row.isTextual() ? row.asText("") : row.path("term").asText(""));
                if (term.isEmpty() || seen.contains(term)) {
                    continue;
                }
                seen.add(term);
                String why = row.isObject() ? row.path("why").asText("") : "";
                if (why.length() > 80) {
                    why = why.substring(0, 80);
                }
                keywords.add(new Keyword(term, why));
                if (keywords.size() >= limit) {
                    break;
                }
            }
        }
        return new KeywordResult(keywords, model);
    }

    /** The object a JSON-mode answer wrapped, or null when the model wrote prose instead. */
    private JsonNode readJson(String raw) {
        if (raw == null) {
            return null;
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return mapper.readTree(raw.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    /** A term only leaves here if it could be searched as it stands. */
    private static String cleanTerm(String value) {
        StringBuilder out = new StringBuilder();
        for (char c : (value == null ? "" : value.toLowerCase(Locale.ROOT)).toCharArray()) {
            out.append(Character.isLetterOrDigit(c) || c == ' ' || c == '-' ? c : ' ');
        }
        String term = out.toString().replaceAll(" +", " ").trim();
        if (term.length() < 3 || term.length() > 48) {
            return "";
        }
        if (term.split(" ").length > 3) {
            return "";
        }
        if (GENERIC.contains(term)) {
            return "";
        }
        return term;
    }

    /** The title a hit shows: its own, or "Untitled" when it carries none. */
    private static String title(SearchHit hit) {
        String title = hit.title() == null ? "" : hit.title().trim();
        return title.isEmpty() ? "Untitled" : title;
    }

    /** The snippet a hit shows: whitespace collapsed, cut to the length the prompt allows. */
    private static String snippet(SearchHit hit) {
        String snippet = hit.snippet() == null ? "" : hit.snippet().replaceAll("\\s+", " ").trim();
        return snippet.length() > SNIPPET_CHARS ? snippet.substring(0, SNIPPET_CHARS) : snippet;
    }

    /** The model to use: the one the caller named, or the configured chat model. */
    private String model(String requested) {
        return requested == null || requested.isBlank() ? props.ollama().chatModel() : requested;
    }

    /** The single user message a completion over the hits is sent as. */
    private static List<Map<String, String>> user(String prompt) {
        return List.of(Map.of("role", "user", "content", prompt));
    }
}
