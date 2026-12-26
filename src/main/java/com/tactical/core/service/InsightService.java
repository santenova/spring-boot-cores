package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.EvidenceGap;
import com.tactical.core.api.Dtos.GapRequest;
import com.tactical.core.api.Dtos.GapResult;
import com.tactical.core.api.Dtos.InventoryRequest;
import com.tactical.core.api.Dtos.InventoryResult;
import com.tactical.core.api.Dtos.InventoryRow;
import com.tactical.core.api.Dtos.InventorySource;
import com.tactical.core.api.Dtos.InventoryTag;
import com.tactical.core.api.Dtos.Keyword;
import com.tactical.core.api.Dtos.KeywordRequest;
import com.tactical.core.api.Dtos.KeywordResult;
import com.tactical.core.api.Dtos.Question;
import com.tactical.core.api.Dtos.QuestionRequest;
import com.tactical.core.api.Dtos.QuestionResult;
import com.tactical.core.api.Dtos.SearchHit;
import com.tactical.core.api.Dtos.SearchRequest;
import com.tactical.core.api.Dtos.SummaryRequest;
import com.tactical.core.api.Dtos.SummaryResult;
import com.tactical.core.config.TacticalProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * The passes that sit beside search: a plain summary of what the current hits say, the keywords a
 * researcher would reach for next, the questions the hits leave open, the evidence they lack, and
 * an inventory of the material itself. Every one of them reads only the titles and snippets already
 * in the hits, and every one of them runs the search itself when the body carries no hits - an
 * empty hits array means the same as leaving it out - so a caller can post a query alone.
 */
@Service
public class InsightService {

    /** A pass reads this many hits at most - more adds length, not signal. */
    private static final int MAX_RESULTS = 40;
    private static final int MAX_KEYWORDS = 20;
    private static final int MAX_QUESTIONS = 20;
    private static final int MAX_GAPS = 20;
    private static final int MAX_INVENTORY = 200;
    private static final int MAX_TAGS = 30;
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
    private final SearchService search;

    /** Wires the model client, the configured chat model and the search a pass runs itself. */
    public InsightService(OllamaClient ollama, ObjectMapper mapper, TacticalProperties props,
                          SearchService search) {
        this.ollama = ollama;
        this.mapper = mapper;
        this.props = props;
        this.search = search;
    }

    /**
     * What the hits add up to: the findings grouped into themes, then one line on what the set
     * does not cover. No citations and no numbering - the cited answer is /api/rag/synthesize.
     */
    public SummaryResult summarize(SummaryRequest request) {
        String query = requireQuery(request.query());
        int limit = request.limit() == null ? MAX_RESULTS : Math.min(Math.max(request.limit(), 1), MAX_RESULTS);
        List<SearchHit> found = hitsOf(query, request.hits(), limit, "summarise");
        List<SearchHit> hits = found.subList(0, Math.min(limit, found.size()));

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
        String query = requireQuery(request.query());
        int limit = request.limit() == null ? 10 : Math.min(Math.max(request.limit(), 1), MAX_KEYWORDS);
        Set<String> seen = known(request.known());
        List<SearchHit> hits = hitsOf(query, request.hits(), MAX_RESULTS, "relate");
        List<String> carried = new ArrayList<>(seen);
        String knownTerms = carried.isEmpty() ? "none" : String.join(", ", carried.subList(0, Math.min(40, carried.size())));

        String prompt = "SEARCH: \"" + query + "\"\n\n"
                + "DOCUMENTS ALREADY FOUND\n" + titles(hits, MAX_TITLE_LINES) + "\n"
                + "TERMS THOSE DOCUMENTS ALREADY CARRY: " + knownTerms + "\n\n"
                + "Name " + limit + " search keywords a researcher would logically reach for next from \"" + query
                + "\" but which the list above does not contain: the neighbouring field, the named methods or standards, the systems, actors, artefacts, causes or consequences the current findings never mention.\n"
                + "Rules:\n"
                + "- one to three words, lowercase, plain text, no punctuation or quotes\n"
                + "- nothing that repeats a term already listed\n"
                + "- no generic words (information, overview, system)\n"
                + "- each must be a term that would actually return documents\n\n"
                + "Return {\"keywords\":[{\"term\":\"...\",\"why\":\"max 8 words\"}]}. No prose.";
        String model = model(request.model());
        String raw = ollama.chat(messages("You map how topics connect. You answer with JSON only, never prose.", prompt), model, true);

        List<Keyword> keywords = new ArrayList<>();
        JsonNode parsed = readJson(raw);
        if (parsed != null) {
            for (JsonNode row : parsed.path("keywords")) {
                String term = cleanTerm(row.isTextual() ? row.asText("") : row.path("term").asText(""));
                if (term.isEmpty() || seen.contains(term)) {
                    continue;
                }
                seen.add(term);
                keywords.add(new Keyword(term, cut(row.isObject() ? row.path("why").asText("") : "", 80)));
                if (keywords.size() >= limit) {
                    break;
                }
            }
        }
        return new KeywordResult(keywords, model);
    }

    /**
     * The questions the hits leave open: what the set raises but does not answer, each with the
     * one thing its answer would settle. A reading list that produces no questions is a list that
     * was read, not one that was used.
     */
    public QuestionResult questions(QuestionRequest request) {
        String query = requireQuery(request.query());
        int limit = request.limit() == null ? 8 : Math.min(Math.max(request.limit(), 1), MAX_QUESTIONS);
        List<SearchHit> hits = hitsOf(query, request.hits(), MAX_RESULTS, "ask about");
        String prompt = "SEARCH: \"" + query + "\"\n\n"
                + "DOCUMENTS ALREADY FOUND\n" + titles(hits, MAX_TITLE_LINES) + "\n"
                + "Name " + limit + " questions a researcher would ask next about \"" + query
                + "\": what these documents raise but do not answer.\n"
                + "Rules:\n"
                + "- each a full question ending in a question mark, at most 20 words\n"
                + "- no yes-or-no questions, and nothing the titles above already answer\n"
                + "- why: at most 8 words on what the answer would settle\n\n"
                + "Return {\"questions\":[{\"question\":\"...\",\"why\":\"...\"}]}. No prose.";
        String model = model(request.model());
        long started = System.currentTimeMillis();
        String raw = ollama.chat(messages(
                "You turn a reading list into the questions it leaves open. You answer with JSON only, never prose.",
                prompt), model, true);

        List<Question> questions = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        JsonNode parsed = readJson(raw);
        if (parsed != null) {
            for (JsonNode row : parsed.path("questions")) {
                String text = cleanQuestion(row.isTextual() ? row.asText("") : row.path("question").asText(""));
                if (text.isEmpty() || !seen.add(text.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                questions.add(new Question(text, cut(row.isObject() ? row.path("why").asText("") : "", 80)));
                if (questions.size() >= limit) {
                    break;
                }
            }
        }
        return new QuestionResult(questions, model, hits.size(), System.currentTimeMillis() - started);
    }

    /**
     * The evidence gaps: what a defensible answer would need that the current set does not carry -
     * a figure, a date, a named method, a contrary finding, a second source - and the query that
     * would go and find it. Every nextQuery is searchable as it stands.
     */
    public GapResult gaps(GapRequest request) {
        String query = requireQuery(request.query());
        int limit = request.limit() == null ? 8 : Math.min(Math.max(request.limit(), 1), MAX_GAPS);
        List<SearchHit> hits = hitsOf(query, request.hits(), MAX_RESULTS, "check");
        String prompt = "SEARCH: \"" + query + "\"\n\n"
                + "DOCUMENTS ALREADY FOUND\n" + titles(hits, MAX_TITLE_LINES) + "\n"
                + "Name " + limit + " evidence gaps in this set for \"" + query
                + "\": what a defensible answer would need that these documents do not provide - missing figures, dates, named methods, contrary findings, a second independent source.\n"
                + "Rules:\n"
                + "- gap: what is missing, at most 15 words\n"
                + "- why: what it would change, at most 10 words\n"
                + "- nextQuery: one to four words that would search for the missing evidence\n\n"
                + "Return {\"gaps\":[{\"gap\":\"...\",\"why\":\"...\",\"nextQuery\":\"...\"}]}. No prose.";
        String model = model(request.model());
        long started = System.currentTimeMillis();
        String raw = ollama.chat(messages(
                "You audit a set of sources for what it cannot yet support. You answer with JSON only, never prose.",
                prompt), model, true);

        List<EvidenceGap> gaps = new ArrayList<>();
        JsonNode parsed = readJson(raw);
        if (parsed != null) {
            for (JsonNode row : parsed.path("gaps")) {
                String gap = cut(row.isTextual() ? row.asText("") : row.path("gap").asText(""), 120);
                if (gap.length() < 4) {
                    continue;
                }
                gaps.add(new EvidenceGap(gap,
                        cut(row.isObject() ? row.path("why").asText("") : "", 80),
                        cleanQuery(row.isObject() ? row.path("nextQuery").asText("") : "")));
                if (gaps.size() >= limit) {
                    break;
                }
            }
        }
        return new GapResult(gaps, model, hits.size(), System.currentTimeMillis() - started);
    }

    /**
     * What was actually retrieved, as a list rather than prose: how many documents the query has,
     * which sources they come from, which tags they carry, and one row per document with the size
     * of the text the hit holds. No model call - an inventory is a fact about the set, not a reading
     * of it - so this is the cheap call to make before spending a completion on the others.
     */
    public InventoryResult inventory(InventoryRequest request) {
        String query = requireQuery(request.query());
        int limit = request.limit() == null ? 50 : Math.min(Math.max(request.limit(), 1), MAX_INVENTORY);
        List<SearchHit> found = hitsOf(query, request.hits(), limit, "count");
        List<SearchHit> hits = found.subList(0, Math.min(limit, found.size()));

        Map<String, Integer> sources = new LinkedHashMap<>();
        Map<String, Integer> tags = new LinkedHashMap<>();
        List<InventoryRow> entries = new ArrayList<>();
        for (SearchHit hit : hits) {
            String source = hit.index() == null || hit.index().isBlank() ? "unknown" : hit.index();
            sources.merge(source, 1, Integer::sum);
            List<String> carried = hit.tags() == null ? List.of() : hit.tags();
            for (String tag : carried) {
                if (tag != null && !tag.isBlank()) {
                    tags.merge(tag.trim(), 1, Integer::sum);
                }
            }
            entries.add(new InventoryRow(hit.id(), title(hit), source, carried, chars(hit)));
        }

        List<InventorySource> sourceRows = new ArrayList<>();
        for (Map.Entry<String, Integer> row : ranked(sources)) {
            sourceRows.add(new InventorySource(row.getKey(), row.getValue()));
        }
        List<InventoryTag> tagRows = new ArrayList<>();
        for (Map.Entry<String, Integer> row : ranked(tags)) {
            if (tagRows.size() >= MAX_TAGS) {
                break;
            }
            tagRows.add(new InventoryTag(row.getKey(), row.getValue()));
        }
        return new InventoryResult(query, found.size(), sourceRows, tagRows, entries);
    }

    /**
     * The hits a pass reads: the ones the body carried, or a hybrid search for the query when it
     * carried none. An empty array means the same as leaving the field out, so a caller never has
     * to make the search call itself before asking what the results say.
     */
    private List<SearchHit> hitsOf(String query, List<SearchHit> sent, int limit, String verb) {
        if (sent != null && !sent.isEmpty()) {
            return sent;
        }
        List<SearchHit> found = search.search(new SearchRequest(query, "hybrid", limit, null, null)).hits();
        if (found == null || found.isEmpty()) {
            throw new ApiException(404, "No hits for this query - nothing to " + verb);
        }
        return found;
    }

    /** The query a pass works from: trimmed, and refused with 400 when it is blank. */
    private static String requireQuery(String raw) {
        String query = raw == null ? "" : raw.trim();
        if (query.isEmpty()) {
            throw new ApiException(400, "A query is required");
        }
        return query;
    }

    /** The terms the caller already has, lowercased and without blanks or repeats. */
    private static Set<String> known(List<String> supplied) {
        Set<String> seen = new LinkedHashSet<>();
        if (supplied != null) {
            for (String known : supplied) {
                String term = known == null ? "" : known.trim().toLowerCase(Locale.ROOT);
                if (!term.isEmpty()) {
                    seen.add(term);
                }
            }
        }
        return seen;
    }

    /** The titles of the first n hits as prompt lines, or "- none" when the set is empty. */
    private static String titles(List<SearchHit> hits, int n) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(hits.size(), n); i++) {
            out.append("- ").append(title(hits.get(i))).append('\n');
        }
        return out.length() == 0 ? "- none\n" : out.toString();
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

    /** A question that leaves here ends in a question mark and is short enough to be useful. */
    private static String cleanQuestion(String value) {
        String text = value == null ? "" : value.replaceAll("\\s+", " ").trim();
        if (text.length() < 8) {
            return "";
        }
        if (text.length() > 200) {
            text = text.substring(0, 200).trim();
        }
        return text.endsWith("?") ? text : text + "?";
    }

    /** A search term only leaves here if it could be searched as it stands. */
    private static String cleanTerm(String value) {
        return searchable(value, 48, 3);
    }

    /** A follow-up query: the same rules, with room for a fourth word. */
    private static String cleanQuery(String value) {
        return searchable(value, 60, 4);
    }

    /** A term reduced to lowercase letters, digits, spaces and hyphens, or empty when unusable. */
    private static String searchable(String value, int maxChars, int maxWords) {
        StringBuilder out = new StringBuilder();
        for (char c : (value == null ? "" : value.toLowerCase(Locale.ROOT)).toCharArray()) {
            out.append(Character.isLetterOrDigit(c) || c == ' ' || c == '-' ? c : ' ');
        }
        String term = out.toString().replaceAll(" +", " ").trim();
        if (term.length() < 3 || term.length() > maxChars) {
            return "";
        }
        if (term.split(" ").length > maxWords) {
            return "";
        }
        if (GENERIC.contains(term)) {
            return "";
        }
        return term;
    }

    /** A value cut to a readable length, so one long answer cannot fill the response. */
    private static String cut(String value, int max) {
        String text = value == null ? "" : value.trim();
        return text.length() > max ? text.substring(0, max).trim() : text;
    }

    /** The counts of a map, largest first, then by name - the order an inventory reads in. */
    private static List<Map.Entry<String, Integer>> ranked(Map<String, Integer> counts) {
        List<Map.Entry<String, Integer>> rows = new ArrayList<>(counts.entrySet());
        rows.sort((left, right) -> {
            int byCount = Integer.compare(right.getValue(), left.getValue());
            return byCount != 0 ? byCount : left.getKey().compareTo(right.getKey());
        });
        return rows;
    }

    /** How much text a hit carries: its snippet as stored, not the trimmed copy a prompt gets. */
    private static int chars(SearchHit hit) {
        return hit.snippet() == null ? 0 : hit.snippet().trim().length();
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

    /** A JSON-mode exchange: one system line on how to answer, then the task itself. */
    private static List<Map<String, String>> messages(String system, String prompt) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", prompt));
        return messages;
    }
}
