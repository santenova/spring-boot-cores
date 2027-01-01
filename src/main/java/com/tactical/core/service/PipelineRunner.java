package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.IngestRequest;
import com.tactical.core.api.Dtos.IngestResult;
import com.tactical.core.api.Dtos.PromptRequest;
import com.tactical.core.api.Dtos.PromptResult;
import com.tactical.core.api.Dtos.RagRequest;
import com.tactical.core.api.Dtos.RagResult;
import com.tactical.core.api.Dtos.SearchHit;
import com.tactical.core.api.Dtos.SearchRequest;
import com.tactical.core.api.Dtos.SearchResult;
import com.tactical.core.api.Dtos.SolutionArea;
import com.tactical.core.api.Dtos.TagCount;
import com.tactical.core.config.TacticalProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Runs a pipeline: every step in order, each one reading what the step before it produced, and
 * one result JSON at the end carrying every step's output, its time and the result of the last
 * one. A step that fails stops the run with the reason it failed, which is more useful than a
 * result assembled from half a pipeline. A step is a search, a tag count, a cited answer, a
 * prompt enhancement, an expertise rank, one model pass, an embedding benchmark, a directory of
 * files imported into one index, or a core built from topics.
 */
@Service
public class PipelineRunner {

    /** What the steps have produced so far: the last search's hits, the tag counts, the last text. */
    private static final class State {
        List<SearchHit> hits = new ArrayList<>();
        List<TagCount> tags = new ArrayList<>();
        String hitsText = "";
        String tagsText = "";
        String text = "";
        String enhanced = "";
        String persona = "";
    }

    private final SearchService search;
    private final RagService rag;
    private final OllamaClient ollama;
    private final PersonaService personas;
    private final PromptEnhanceService prompts;
    private final ExpertiseRanker ranker;
    private final EmbeddingBenchmark embeddings;
    private final LlmSpeedTest speeds;
    private final IngestService ingest;
    private final FileIngestService files;
    private final TacticalProperties props;

    /** Wires retrieval, synthesis, the model client, the persona registry and the tuning values. */
    public PipelineRunner(SearchService search, RagService rag, OllamaClient ollama, PersonaService personas,
                          PromptEnhanceService prompts, ExpertiseRanker ranker, EmbeddingBenchmark embeddings,
                          LlmSpeedTest speeds, IngestService ingest, FileIngestService files,
                          TacticalProperties props) {
        this.search = search;
        this.rag = rag;
        this.ollama = ollama;
        this.personas = personas;
        this.prompts = prompts;
        this.ranker = ranker;
        this.embeddings = embeddings;
        this.speeds = speeds;
        this.ingest = ingest;
        this.files = files;
        this.props = props;
    }

    /** Executes every step and answers with the result JSON a caller keeps. */
    public Map<String, Object> run(Map<String, Object> pipeline, Map<String, Object> input) {
        Map<String, Object> request = input == null ? Map.of() : input;
        String query = text(request.get("query"));
        if (query.isBlank()) {
            throw new ApiException(400, "A query is required to run a pipeline");
        }
        List<Map<String, Object>> steps = steps(pipeline);
        if (steps.isEmpty()) {
            throw new ApiException(400, "This pipeline has no steps");
        }
        String runModel = text(request.get("model"));
        String runPersona = text(request.get("persona"));
        State state = new State();
        List<Map<String, Object>> results = new ArrayList<>();
        Object last = null;
        boolean ok = true;
        String error = "";
        long started = System.currentTimeMillis();
        Instant startedAt = Instant.now();

        for (Map<String, Object> step : steps) {
            String type = text(step.get("type"));
            // A step may override the model and the persona the run was called with
            String model = text(step.get("model")).isBlank() ? runModel : text(step.get("model"));
            String persona = text(step.get("persona")).isBlank() ? runPersona : text(step.get("persona"));
            String id = text(step.get("id"));
            long stepStart = System.currentTimeMillis();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("step", id.isBlank() ? "step-" + (results.size() + 1) : id);
            result.put("type", type);
            try {
                last = execute(step, query, model, persona, state);
                result.put("ok", true);
                result.put("output", last);
                result.put("summary", summary(last));
            } catch (RuntimeException stepError) {
                result.put("ok", false);
                result.put("error", String.valueOf(stepError.getMessage()));
                result.put("ms", System.currentTimeMillis() - stepStart);
                results.add(result);
                ok = false;
                error = "Step " + result.get("step") + " (" + type + ") failed: " + stepError.getMessage();
                break;
            }
            result.put("ms", System.currentTimeMillis() - stepStart);
            results.add(result);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", ok);
        body.put("id", text(pipeline.get("id")));
        body.put("name", text(pipeline.get("name")));
        body.put("query", query);
        body.put("startedAt", startedAt.toString());
        body.put("finishedAt", Instant.now().toString());
        body.put("tookMs", System.currentTimeMillis() - started);
        body.put("steps", results);
        body.put("result", last);
        body.put("hits", state.hits.size());
        if (!ok) {
            body.put("error", error);
        }
        return body;
    }

    /**
     * Reorders the hits on the query's own terms: a term in the title counts double, in the
     * snippet once, and a tag equal to a term twice again, so the sources a cited answer reads
     * are the ones that talk about the question rather than the ones a retriever ranked first.
     * It is a lexical pass, so it costs no model call and no embedding.
     */
    private static List<SearchHit> rerank(List<SearchHit> hits, String query) {
        List<String> terms = Keywords.top(query, 12);
        Map<String, Double> scores = new LinkedHashMap<>();
        for (SearchHit hit : hits) {
            String title = hit.title() == null ? "" : hit.title().toLowerCase(Locale.ROOT);
            String snippet = hit.snippet() == null ? "" : hit.snippet().toLowerCase(Locale.ROOT);
            double score = 0;
            for (String term : terms) {
                if (title.contains(term)) {
                    score += 2;
                }
                if (snippet.contains(term)) {
                    score += 1;
                }
                if (hit.tags() != null && hit.tags().contains(term)) {
                    score += 2;
                }
            }
            scores.put(hit.index() + ":" + hit.id(), score);
        }
        List<SearchHit> ranked = new ArrayList<>(hits);
        ranked.sort((a, b) -> Double.compare(scores.getOrDefault(b.index() + ":" + b.id(), 0.0),
                scores.getOrDefault(a.index() + ":" + a.id(), 0.0)));
        return ranked;
    }

    /**
     * One step. A search runs BM25, kNN or hybrid, and a search carrying tags becomes the
     * tag-scoped kNN; a tag count is the cluster's own aggregation; a rag step answers from the
     * hits of the search before it; an llm step is one completion over the prompt, with the
     * placeholders filled from what the earlier steps produced; a fileImport step imports a
     * directory of files and an ingest step builds a core from topics.
     */
    private Object execute(Map<String, Object> step, String query, String model, String persona, State state) {
        String type = text(step.get("type")).toLowerCase(Locale.ROOT);
        switch (type) {
            case "search": {
                List<String> tags = strings(step.get("tags"));
                for (int i = 0; i < tags.size(); i++) {
                    tags.set(i, render(tags.get(i), query, state));
                }
                String mode = text(step.get("mode")).isBlank() ? "text" : text(step.get("mode"));
                SearchRequest request = new SearchRequest(query, mode, number(step.get("k")),
                        strings(step.get("cores")), tags);
                SearchResult result = tags.isEmpty()
                        ? search.search(request)
                        : search.tagSearch(tags, request.k(), request.cores());
                state.hits = new ArrayList<>(result.hits());
                state.hitsText = hitsText(state.hits);
                state.text = state.hitsText;
                return result;
            }
            case "tagcounts": {
                List<TagCount> counts = search.tagCounts(strings(step.get("cores")));
                state.tags = counts;
                state.tagsText = tagsText(counts);
                state.text = state.tagsText;
                return counts;
            }
            case "rerank": {
                if (state.hits.isEmpty()) {
                    throw new ApiException(409, "No hits from the search before this step - nothing to rerank");
                }
                int from = state.hits.size();
                int keep = number(step.get("top")) == null ? 8 : Math.max(1, Math.min(number(step.get("top")), 50));
                List<SearchHit> ranked = rerank(state.hits, query);
                state.hits = new ArrayList<>(ranked.subList(0, Math.min(keep, ranked.size())));
                state.hitsText = hitsText(state.hits);
                state.text = state.hitsText;
                Map<String, Object> order = new LinkedHashMap<>();
                order.put("hits", state.hits);
                order.put("kept", state.hits.size());
                order.put("from", from);
                order.put("note", "RERANKED ON THE QUERY'S OWN TERMS - NO MODEL CALL");
                return order;
            }
            case "rag": {
                if (state.hits.isEmpty()) {
                    throw new ApiException(409, "No hits from the search before this step - nothing to answer from");
                }
                String directive = persona.isBlank() ? null : personas.require(persona).systemPrompt();
                RagResult result = rag.synthesize(new RagRequest(query, state.hits, number(step.get("limit"))),
                        directive, model.isBlank() ? null : model);
                state.text = result.answer();
                return result;
            }
            case "enhance": {
                PromptResult result = prompts.enhance(new PromptRequest(query, text(step.get("style")),
                        text(step.get("audience")), model.isBlank() ? null : model));
                state.enhanced = result.prompt();
                state.text = result.prompt();
                return result;
            }
            case "expertise": {
                Integer wanted = number(step.get("top"));
                ExpertiseRanker.Rank result = ranker.rank(query, wanted == null ? 5 : wanted,
                        model.isBlank() ? null : model);
                state.persona = result.personas().isEmpty() ? "" : result.personas().get(0).persona();
                StringBuilder lines = new StringBuilder();
                for (SolutionArea area : result.areas()) {
                    lines.append(area.area()).append(" (").append(area.score()).append(')');
                    if (!area.why().isBlank()) {
                        lines.append(" - ").append(area.why());
                    }
                    lines.append('\n');
                }
                state.text = lines.toString().trim();
                return result;
            }
            case "embedding": {
                Map<String, Object> result = embeddings.run(
                        text(step.get("text")).isBlank() ? query : text(step.get("text")),
                        number(step.get("runs")), strings(step.get("models")),
                        Boolean.TRUE.equals(step.get("activate")));
                state.text = fastestLine(result);
                return result;
            }
            case "speedtest": {
                // The Ollama endpoints of the index unless the step names others: one short ping
                // each, timed, with the model list every host serves kept beside the ping times
                Map<String, Object> result = speeds.run(strings(step.get("endpoints")),
                        number(step.get("runs")), text(step.get("probe")));
                state.text = LlmSpeedTest.summary(result);
                return result;
            }
            case "ingest": {
                // The topics default to the query the run was called with, so a step only names
                // them when it builds a core from something else
                List<String> queries = strings(step.get("queries"));
                if (queries.isEmpty()) {
                    queries = new ArrayList<>(List.of(query));
                }
                for (int i = 0; i < queries.size(); i++) {
                    queries.set(i, render(queries.get(i), query, state));
                }
                IngestResult result = ingest.run(new IngestRequest(queries, text(step.get("coreName")),
                        flag(step.get("expandQueries")), flag(step.get("embed")),
                        number(step.get("resultLimit")), flag(step.get("skipSingleTag")),
                        flag(step.get("relevanceCheck")), decimal(step.get("relevanceThreshold")),
                        strings(step.get("sourceIndices"))));
                state.text = result.index() + ": " + result.indexed() + " documents indexed, "
                        + result.vectors() + " vectors";
                return result;
            }
            case "fileimport": {
                // The directory is read here and every file goes through the posted-file path, so
                // the records, the mapping and the ledger are the ones an upload produces
                FileIngestOptions options = new FileIngestOptions(text(step.get("index")), text(step.get("mode")),
                        text(step.get("array")), text(step.get("include")), text(step.get("exclude")),
                        Boolean.TRUE.equals(step.get("flatten")), text(step.get("idField")),
                        text(step.get("idMode")), text(step.get("mapping")),
                        !Boolean.FALSE.equals(step.get("recreate")), Boolean.TRUE.equals(step.get("append")),
                        Boolean.TRUE.equals(step.get("dryRun")), text(step.get("vector")),
                        text(step.get("source")), text(step.get("embed")), text(step.get("densevector")));
                Map<String, Object> result = files.ingestDirectory(text(step.get("directory")), options);
                state.text = result.get("files") + " files into " + result.get("index") + ": "
                        + result.get("indexed") + " documents indexed";
                return result;
            }
            case "llm": {
                // persona auto (or {{persona}}) speaks as the top-ranked persona of the expertise
                // step before it, which is how a solution is written in the voice that fits it
                String voice = persona;
                if (voice.isBlank() || "auto".equalsIgnoreCase(voice) || "{{persona}}".equals(voice)) {
                    voice = state.persona;
                }
                List<Map<String, String>> messages = new ArrayList<>();
                if (!voice.isBlank()) {
                    messages.add(Map.of("role", "system", "content", personas.require(voice).systemPrompt()));
                }
                messages.add(Map.of("role", "user", "content", render(text(step.get("prompt")), query, state)));
                String answer = ollama.chat(messages,
                        model.isBlank() ? props.ollama().chatModel() : model,
                        Boolean.TRUE.equals(step.get("json")));
                state.text = answer;
                return answer;
            }
            default:
                throw new ApiException(400, "Unknown step type \"" + type + "\"");
        }
    }

    /** Fills the placeholders of a prompt or a tag with what the earlier steps produced. */
    private static String render(String template, String query, State state) {
        if (template == null) {
            return "";
        }
        return template
                .replace("{{query}}", query)
                .replace("{{enhanced}}", state.enhanced.isBlank() ? query : state.enhanced)
                .replace("{{hits}}", state.hitsText)
                .replace("{{tags}}", state.tagsText)
                .replace("{{input}}", state.text);
    }

    /** The hits as numbered lines, which is the shape a prompt reads best. */
    private static String hitsText(List<SearchHit> hits) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            SearchHit hit = hits.get(i);
            out.append(i + 1).append(". ").append(hit.title());
            if (hit.snippet() != null && !hit.snippet().isBlank()) {
                out.append(" - ").append(hit.snippet());
            }
            out.append('\n');
        }
        return out.toString().trim();
    }

    /** The tag counts as one line, so a prompt can quote the landscape it is written about. */
    private static String tagsText(List<TagCount> tags) {
        StringBuilder out = new StringBuilder();
        for (TagCount tag : tags) {
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(tag.tag()).append(" (").append(tag.count()).append(')');
        }
        return out.toString();
    }

    /** The fastest model of a benchmark as one line, so a later prompt can quote which one won. */
    private static String fastestLine(Map<String, Object> benchmark) {
        Object value = benchmark.get("fastest");
        if (!(value instanceof Map<?, ?> row)) {
            return "no embedding model answered";
        }
        return row.get("endpoint") + " / " + row.get("model") + " - " + row.get("ms") + " ms, "
                + row.get("dims") + " dims";
    }

    /** One short line per step, so the result JSON reads without expanding every output. */
    private static String summary(Object output) {
        if (output instanceof SearchResult result) {
            return result.hits().size() + " hits of " + result.total();
        }
        if (output instanceof RagResult result) {
            return result.sources().size() + " sources, " + result.answer().length() + " characters";
        }
        if (output instanceof PromptResult result) {
            return "enhanced prompt, " + result.prompt().length() + " characters";
        }
        if (output instanceof ExpertiseRanker.Rank rank) {
            return rank.areas().size() + " areas, " + rank.personas().size() + " personas";
        }
        if (output instanceof Map<?, ?> map && map.containsKey("pings")) {
            return LlmSpeedTest.summary(map);
        }
        if (output instanceof Map<?, ?> map && map.containsKey("fastest")) {
            Object rows = map.get("models");
            return rows instanceof List<?> list ? list.size() + " models timed" : "embedding benchmark";
        }
        if (output instanceof IngestResult result) {
            return result.indexed() + " documents into " + result.index();
        }
        if (output instanceof Map<?, ?> map && map.containsKey("files")) {
            return map.get("files") + " files, " + map.get("indexed") + " documents into " + map.get("index");
        }
        if (output instanceof List<?> items) {
            return items.size() + " rows";
        }
        return output == null ? "no output" : String.valueOf(output).length() + " characters";
    }

    /** The step list of a pipeline document, refused when it is not an array of objects. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> steps(Map<String, Object> pipeline) {
        Object value = pipeline.get("steps");
        if (!(value instanceof List<?> list)) {
            throw new ApiException(400, "This pipeline has no steps array");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                out.add((Map<String, Object>) map);
            }
        }
        return out;
    }

    /** A field read as a comma-separated list, or as the list it already is. */
    private static List<String> strings(Object value) {
        List<String> out = new ArrayList<>();
        if (value == null) {
            return out;
        }
        if (value instanceof List<?> items) {
            for (Object item : items) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
            return out;
        }
        for (String part : String.valueOf(value).split(",")) {
            if (!part.isBlank()) {
                out.add(part.trim());
            }
        }
        return out;
    }

    /** A switch, or null when the step did not send it: the service applies its own default then. */
    private static Boolean flag(Object value) {
        return value == null ? null : Boolean.valueOf(String.valueOf(value).trim());
    }

    /** A numeric field, or null when it was not sent: the services apply their own defaults then. */
    private static Integer number(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null || String.valueOf(value).isBlank() ? null : Integer.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    /** A decimal field such as a relevance threshold, or null when it was not sent. */
    private static Double decimal(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return value == null || String.valueOf(value).isBlank() ? null : Double.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    /** A field read as text, with null and a missing field both empty. */
    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}

