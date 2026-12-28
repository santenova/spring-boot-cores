package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * The idea pipeline: the idea list of a prompt, the search over it, and the expansion of every idea,
 * each one its own call and all of them in one index. Every record carries its record_type, its
 * prompt_fingerprint, its run_version and its evolution_generation, and an idea, a search hit and an
 * expansion are tied together by the idea id, so the three stages can be chained and read apart.
 *
 * A run is a version of one prompt: the fingerprint is the prompt folded to lowercase with its runs
 * of space collapsed, so the same request written twice is the same prompt, and run_version is the
 * next number that prompt has not used. A rerun never rewrites the ideas of the run before it. The
 * evolution generation is a second, independent counter: a run that names its parent records the run
 * and the generation it was refined from and takes the generation after it, and a run asked for with
 * evolve true takes the next generation of that prompt, so a vital-list refinement is its own layer
 * over the run counter rather than a replacement of it.
 *
 * The stages are incremental on purpose. Ideas are written batch by batch as the model answers, and
 * a batch that fails leaves everything before it stored and reports the index to resume from, so a
 * hundred ideas survive a model that stalls at the sixtieth. An expansion is written per idea and an
 * idea that already has one is skipped, so a set that was cut short is continued rather than redone.
 */
@Service
public class IdeaPipeline {

    /** The one index every stage of the pipeline writes to. */
    public static final String INDEX = "knowledge_network_ideas";

    private static final Logger log = LoggerFactory.getLogger(IdeaPipeline.class);

    private static final String SYSTEM = "You answer with one JSON object only: no prose, no markdown, "
            + "no code fence around it.";

    /** The idea ids an es-cli answer names, so a CLI search resolves to the same records. */
    private static final Pattern IDS = Pattern.compile("idea_[A-Za-z0-9]+(?:_[A-Za-z0-9]+)*");

    private final OllamaClient ollama;
    private final EsClient es;
    private final ObjectMapper mapper;
    private final NetworkLog networkLog;
    private final PersonaIndexer indexer;
    private final ToolRegistry registry;
    private final int defaultCount;
    private final int batchSize;
    private final int defaultSteps;

    /**
     * Wires the model client, the cluster the records are filed in, the persona index that routes a
     * search and the tool registry that runs es-cli, with the three defaults: tactical.ideas.count
     * (a hundred ideas), tactical.ideas.batch (ten ideas per model call) and tactical.ideas.steps
     * (a hundred points in one plan).
     */
    public IdeaPipeline(OllamaClient ollama, EsClient es, ObjectMapper mapper, NetworkLog networkLog,
                        PersonaIndexer indexer, ToolRegistry registry, Environment env) {
        this.ollama = ollama;
        this.es = es;
        this.mapper = mapper;
        this.networkLog = networkLog;
        this.indexer = indexer;
        this.registry = registry;
        this.defaultCount = Math.max(1,
                Math.min(200, env.getProperty("tactical.ideas.count", Integer.class, 100)));
        this.batchSize = Math.max(1,
                Math.min(25, env.getProperty("tactical.ideas.batch", Integer.class, 10)));
        this.defaultSteps = Math.max(5,
                Math.min(200, env.getProperty("tactical.ideas.steps", Integer.class, 100)));
    }

    // ------------------------------------------------------------------ stage 1: the idea list

    /**
     * Writes the idea list of one prompt. The run version is the next one that prompt has not used,
     * unless the body names a run_version to append to; the evolution generation is the parent's plus
     * one when a parent is named, the next generation of the prompt when evolve is true, and zero
     * otherwise. The ideas are asked for in batches and each one is filed as it is written, so a batch
     * that fails leaves the ones before it stored and answers the index to resume from.
     */
    public Map<String, Object> generate(Map<String, Object> body) {
        String prompt = text(body.get("prompt"));
        if (prompt.isEmpty()) {
            throw new ApiException(400, "An idea run needs a prompt");
        }
        String fingerprint = fingerprint(prompt);
        String conversation = text(body.get("conversation"));
        if (conversation.isEmpty()) {
            conversation = "ideas_" + fingerprint;
        }
        int count = clamp(number(body.get("count"), defaultCount), 1, 200);
        int batch = clamp(number(body.get("batch"), batchSize), 1, 25);
        int from = clamp(number(body.get("from"), 1), 1, count);
        String model = text(body.get("model"));
        if (model.isEmpty()) {
            model = ollama.chatModel();
        }
        List<String> categories = lists(body.get("categories"));
        List<String> goals = lists(body.get("goals"));
        Integer parentRun = number(body.get("parentRun"));
        Integer parentGeneration = number(body.get("parentGeneration"));
        boolean evolve = flag(body.get("evolve"));

        Integer asked = number(body.get("runVersion"));
        int run = asked != null && asked > 0 ? asked : nextRun(fingerprint);
        int generation = parentGeneration != null ? parentGeneration + 1
                : evolve ? nextGeneration(fingerprint) : 0;
        String turn = turn();

        Map<String, Object> header = new LinkedHashMap<>();
        header.put("record_type", "run");
        header.put("stage", "generating");
        header.put("run_id", runId(fingerprint, run, generation));
        header.put("prompt", clip(prompt, 1000));
        header.put("prompt_fingerprint", fingerprint);
        header.put("run_version", run);
        header.put("evolution_generation", generation);
        header.put("parent_run", parentRun == null ? 0 : parentRun);
        header.put("parent_generation", parentGeneration == null ? -1 : parentGeneration);
        header.put("requested", count);
        header.put("categories", categories);
        header.put("goals", goals);
        header.put("conversation", conversation);
        header.put("turn", turn);
        header.put("model", model);
        header.put("created_at", Instant.now().getEpochSecond());
        file(runId(fingerprint, run, generation), header);

        List<Map<String, Object>> made = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        int next = from;
        boolean complete = true;
        while (next <= count) {
            int size = Math.min(batch, count - next + 1);
            List<Map<String, Object>> ideas;
            try {
                ideas = ask(prompt, categories, goals, next, size, titles, model);
            } catch (RuntimeException error) {
                log.warn("The ideas {}..{} of {} could not be asked for: {}", next, next + size - 1,
                        fingerprint, error.getMessage());
                complete = false;
                break;
            }
            if (ideas.isEmpty()) {
                complete = false;
                break;
            }
            for (Map<String, Object> idea : ideas) {
                if (next > count) {
                    break;
                }
                String id = ideaId(fingerprint, run, generation, next);
                Map<String, Object> doc = new LinkedHashMap<>(idea);
                doc.put("record_type", "idea");
                doc.put("stage", "generated");
                doc.put("idea_id", id);
                doc.put("index", next);
                doc.put("prompt", clip(prompt, 1000));
                doc.put("prompt_fingerprint", fingerprint);
                doc.put("run_version", run);
                doc.put("evolution_generation", generation);
                doc.put("parent_run", header.get("parent_run"));
                doc.put("parent_generation", header.get("parent_generation"));
                doc.put("categories", categories);
                doc.put("goals", goals);
                doc.put("conversation", conversation);
                doc.put("turn", turn);
                doc.put("model", model);
                doc.put("created_at", Instant.now().getEpochSecond());
                file(id, doc);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", id);
                row.put("index", next);
                row.put("title", text(doc.get("title")));
                made.add(row);
                titles.add(text(doc.get("title")));
                next++;
            }
        }

        int stored = count(fingerprint, run, generation, "idea");
        header.put("stage", complete && stored >= count ? "complete" : "partial");
        header.put("ideas_stored", stored);
        header.put("next_index", next);
        file(runId(fingerprint, run, generation), header);
        networkLog.write(turn, conversation, "ideas", "", clip(prompt, 400),
                Map.of("run_version", run, "evolution_generation", generation,
                        "stored", stored, "requested", count, "next_index", next));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("prompt", prompt);
        out.put("prompt_fingerprint", fingerprint);
        out.put("conversation", conversation);
        out.put("run_version", run);
        out.put("evolution_generation", generation);
        out.put("parent_run", header.get("parent_run"));
        out.put("parent_generation", header.get("parent_generation"));
        out.put("requested", count);
        out.put("stored", made.size());
        out.put("ideas_stored", stored);
        out.put("next_index", next);
        out.put("complete", complete && stored >= count);
        out.put("turn", turn);
        out.put("model", model);
        out.put("ideas", made);
        return out;
    }

    /** One batch of ideas, distinct from the ones already written for this run. */
    private List<Map<String, Object>> ask(String prompt, List<String> categories, List<String> goals,
                                         int first, int size, List<String> known, String model) {
        StringBuilder ask = new StringBuilder();
        ask.append("Subject: ").append(prompt).append('\n');
        if (!categories.isEmpty()) {
            ask.append("Categories the situations must cover: ")
                    .append(String.join(", ", categories)).append('\n');
        }
        if (!goals.isEmpty()) {
            ask.append("Goals every situation must serve: ")
                    .append(String.join(", ", goals)).append('\n');
        }
        ask.append("Write ").append(size).append(" distinct win-win situations that support that subject, "
                + "numbered ").append(first).append(" to ").append(first + size - 1).append(".\n");
        if (!known.isEmpty()) {
            ask.append("These are already written, do not repeat them or restate them:\n");
            // the last forty are enough to keep a batch distinct without growing the call forever
            for (String title : known.subList(Math.max(0, known.size() - 40), known.size())) {
                ask.append("- ").append(title).append('\n');
            }
        }
        ask.append("Answer with one JSON object only: {\"ideas\":[{\"title\":\"...\","
                + "\"partnership\":\"who partners with whom\",\"win_win\":\"what each side gains\","
                + "\"summary\":\"two sentences on how it works\"}]}");
        JsonNode json = json(messages(ask.toString()), model);
        List<Map<String, Object>> out = new ArrayList<>();
        JsonNode array = json.path("ideas");
        if (!array.isArray()) {
            array = json.path("situations");
        }
        if (!array.isArray()) {
            return out;
        }
        for (JsonNode node : array) {
            String title = text(node.path("title").asText(""));
            if (title.isEmpty()) {
                continue;
            }
            Map<String, Object> idea = new LinkedHashMap<>();
            idea.put("title", clip(title, 200));
            idea.put("partnership", clip(node.path("partnership").asText(""), 400));
            idea.put("win_win", clip(node.path("win_win").asText(node.path("win-win").asText("")), 600));
            idea.put("summary", clip(node.path("summary").asText(""), 1200));
            out.add(idea);
        }
        return out;
    }

    // ------------------------------------------------------- the version a network turn reports

    /**
     * The version a network turn belongs to when it produced no ideas of its own: the newest run of
     * that prompt, so the turn reports the generation its ideas already have, or zero and zero when
     * the prompt has none yet. Nothing is written, so a plain turn never opens a version.
     */
    public Map<String, Object> version(String prompt) {
        String fingerprint = fingerprint(prompt == null ? "" : prompt);
        int run = 0;
        int generation = 0;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 1);
        body.put("query", Map.of("bool", Map.of("filter", List.of(
                Map.of("term", Map.of("record_type", "run")),
                Map.of("term", Map.of("prompt_fingerprint", fingerprint))))));
        body.put("sort", List.of(Map.of("run_version", Map.of("order", "desc"))));
        try {
            JsonNode newest = es.post("/" + INDEX + "/_search", body)
                    .path("hits").path("hits").path(0).path("_source");
            run = newest.path("run_version").asInt(0);
            generation = newest.path("evolution_generation").asInt(0);
        } catch (RuntimeException error) {
            log.debug("The version of {} could not be read: {}", fingerprint, error.getMessage());
        }
        return version(fingerprint, run, generation, count(fingerprint, run, generation, "idea"), false);
    }

    /**
     * Files what a network turn produced into the shared index under a new run version of the prompt,
     * and answers that version so the turn can report it. Each manifest becomes an idea record of the
     * run, carrying the project id it came from, so the manifests a turn wrote are searched and
     * expanded by the same three stages as any other idea, and a rerun of the prompt is a new run
     * version that leaves the one before it where it is.
     */
    public Map<String, Object> recordTurn(String prompt, String conversation, String turn,
                                          List<Map<String, Object>> manifests, String model) {
        String fingerprint = fingerprint(prompt);
        int run = nextRun(fingerprint);
        int generation = 0;
        String headerId = runId(fingerprint, run, generation);
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("record_type", "run");
        header.put("stage", "turn");
        header.put("run_id", headerId);
        header.put("prompt", clip(prompt, 1000));
        header.put("prompt_fingerprint", fingerprint);
        header.put("run_version", run);
        header.put("evolution_generation", generation);
        header.put("parent_run", 0);
        header.put("parent_generation", -1);
        header.put("requested", manifests.size());
        header.put("ideas_stored", manifests.size());
        header.put("next_index", manifests.size() + 1);
        header.put("conversation", conversation);
        header.put("turn", turn);
        header.put("model", model);
        header.put("created_at", Instant.now().getEpochSecond());
        file(headerId, header);

        List<String> ids = new ArrayList<>();
        int index = 0;
        for (Map<String, Object> manifest : manifests) {
            index++;
            String id = ideaId(fingerprint, run, generation, index);
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("record_type", "idea");
            doc.put("stage", "generated");
            doc.put("source", "network");
            doc.put("idea_id", id);
            doc.put("index", index);
            doc.put("project_id", text(manifest.get("id")));
            doc.put("title", text(manifest.get("title")));
            doc.put("partnership", text(manifest.get("partnership")));
            doc.put("win_win", text(manifest.get("win_win")));
            doc.put("summary", text(manifest.get("summary")));
            doc.put("prompt", clip(prompt, 1000));
            doc.put("prompt_fingerprint", fingerprint);
            doc.put("run_version", run);
            doc.put("evolution_generation", generation);
            doc.put("conversation", conversation);
            doc.put("turn", turn);
            doc.put("model", model);
            doc.put("created_at", Instant.now().getEpochSecond());
            file(id, doc);
            ids.add(id);
        }
        networkLog.write(turn, conversation, "version", "", clip(prompt, 400),
                Map.of("run_version", run, "evolution_generation", generation,
                        "ideas", manifests.size()));
        Map<String, Object> out = version(fingerprint, run, generation, manifests.size(), true);
        out.put("ids", ids);
        return out;
    }

    /** One version as the network reports it. */
    private static Map<String, Object> version(String fingerprint, int run, int generation,
                                               int ideas, boolean opened) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("prompt_fingerprint", fingerprint);
        out.put("run_version", run);
        out.put("evolution_generation", generation);
        out.put("ideas", ideas);
        out.put("opened", opened);
        return out;
    }

    // ------------------------------------------------------------------ stage 2: the search

    /**
     * Searches the ideas one run stored. The nearest persona of the index routes the query, its
     * keywords are read, and the matches are filed as one search record carrying the idea ids they
     * found, the run version and the generation they belong to. engine=es-cli runs the same search
     * through the es-cli tool and falls back to the cluster when the CLI does not answer.
     */
    public Map<String, Object> search(Map<String, Object> body) {
        String prompt = text(body.get("prompt"));
        String query = text(body.get("query"));
        if (query.isEmpty()) {
            query = prompt;
        }
        if (query.isEmpty()) {
            throw new ApiException(400, "A search needs a prompt or a query");
        }
        String fingerprint = text(body.get("promptFingerprint"));
        if (fingerprint.isEmpty() && !prompt.isEmpty()) {
            fingerprint = fingerprint(prompt);
        }
        Integer run = number(body.get("runVersion"));
        Integer generation = number(body.get("generation"));
        int limit = clamp(number(body.get("limit"), 10), 1, 100);
        String engine = text(body.get("engine"));
        String model = text(body.get("model"));
        if (model.isEmpty()) {
            model = ollama.chatModel();
        }
        String conversation = text(body.get("conversation"));
        if (conversation.isEmpty()) {
            conversation = fingerprint.isEmpty() ? "ideas_search" : "ideas_" + fingerprint;
        }
        String turn = turn();

        String route = route(query);
        List<String> terms = terms(query, model);
        List<Map<String, Object>> hits = List.of();
        if ("es-cli".equalsIgnoreCase(engine)) {
            hits = cli(query, limit);
        }
        if (hits.isEmpty()) {
            hits = matches(query, terms, fingerprint, run, generation, limit);
        }

        String id = "srch_" + (fingerprint.isEmpty() ? "all" : fingerprint)
                + "_v" + (run == null ? 0 : run) + "_g" + (generation == null ? 0 : generation)
                + "_" + Integer.toHexString(query.toLowerCase(Locale.ROOT).hashCode());
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("record_type", "search");
        doc.put("stage", "searched");
        doc.put("search_id", id);
        doc.put("query", clip(query, 600));
        doc.put("terms", terms);
        doc.put("route", route);
        doc.put("engine", hits.isEmpty() && "es-cli".equalsIgnoreCase(engine) ? "es-cli-fallback"
                : "es-cli".equalsIgnoreCase(engine) ? "es-cli" : "cluster");
        doc.put("hits", hits);
        doc.put("hit_count", hits.size());
        doc.put("prompt_fingerprint", fingerprint);
        if (run != null) {
            doc.put("run_version", run);
        }
        if (generation != null) {
            doc.put("evolution_generation", generation);
        }
        doc.put("conversation", conversation);
        doc.put("turn", turn);
        doc.put("created_at", Instant.now().getEpochSecond());
        file(id, doc);
        networkLog.write(turn, conversation, "ideas-search", route, clip(query, 400),
                Map.of("searchId", id, "hits", hits.size(),
                        "run_version", run == null ? 0 : run,
                        "evolution_generation", generation == null ? 0 : generation));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("search_id", id);
        out.put("query", query);
        out.put("terms", terms);
        out.put("route", route);
        out.put("engine", doc.get("engine"));
        out.put("prompt_fingerprint", fingerprint);
        out.put("run_version", run);
        out.put("evolution_generation", generation);
        out.put("count", hits.size());
        out.put("hits", hits);
        return out;
    }

    /** The persona that should frame this query: the nearest one of the index, empty when none. */
    private String route(String query) {
        try {
            List<PersonaIndexer.Match> nearest = indexer.nearest(query, 1);
            return nearest.isEmpty() ? "" : nearest.get(0).id();
        } catch (RuntimeException error) {
            log.debug("The query could not be routed to a persona: {}", error.getMessage());
            return "";
        }
    }

    /** The keywords of a query, asked for once; a model that cannot answer leaves the query alone. */
    private List<String> terms(String query, String model) {
        String ask = "Query: " + query + "\n"
                + "Name the 4 keywords that find the situations this query is about, one word or a "
                + "short phrase each.\n"
                + "Answer with one JSON object only: {\"terms\":[\"...\"]}";
        try {
            return strings(json(messages(ask), model).path("terms"));
        } catch (RuntimeException error) {
            log.debug("The keywords of the query could not be read: {}", error.getMessage());
            return List.of();
        }
    }

    /** The ideas of one run that match a query, best first. */
    private List<Map<String, Object>> matches(String query, List<String> terms, String fingerprint,
                                              Integer run, Integer generation, int limit) {
        List<Object> filter = new ArrayList<>();
        filter.add(Map.of("term", Map.of("record_type", "idea")));
        if (!fingerprint.isEmpty()) {
            filter.add(Map.of("term", Map.of("prompt_fingerprint", fingerprint)));
        }
        if (run != null) {
            filter.add(Map.of("term", Map.of("run_version", run)));
        }
        if (generation != null) {
            filter.add(Map.of("term", Map.of("evolution_generation", generation)));
        }
        Set<String> unique = new LinkedHashSet<>();
        unique.add(query);
        unique.addAll(terms);
        List<Object> should = new ArrayList<>();
        for (String term : unique) {
            if (term.isBlank()) {
                continue;
            }
            should.add(Map.of("multi_match", Map.of("query", term,
                    "fields", List.of("title^3", "win_win^2", "partnership^2", "summary"))));
        }
        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("filter", filter);
        if (!should.isEmpty()) {
            bool.put("should", should);
            bool.put("minimum_should_match", 1);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", limit);
        body.put("query", Map.of("bool", bool));
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            JsonNode answer = es.post("/" + INDEX + "/_search", body);
            for (JsonNode hit : answer.path("hits").path("hits")) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("idea_id", hit.path("_id").asText(""));
                row.put("score", hit.path("_score").asDouble(0));
                row.put("title", hit.path("_source").path("title").asText(""));
                row.put("summary", clip(hit.path("_source").path("summary").asText(""), 400));
                row.put("run_version", hit.path("_source").path("run_version").asInt(0));
                row.put("evolution_generation",
                        hit.path("_source").path("evolution_generation").asInt(0));
                out.add(row);
            }
        } catch (RuntimeException error) {
            log.warn("The ideas could not be searched: {}", error.getMessage());
        }
        return out;
    }

    /** The same search through the es-cli tool; an empty list when the CLI does not answer. */
    private List<Map<String, Object>> cli(String query, int limit) {
        Map<String, String> args = new LinkedHashMap<>();
        args.put("args", "-i " + INDEX + " -q \"" + query.replace("\"", "") + "\" --size " + limit);
        String printed;
        try {
            printed = String.valueOf(registry.run("es-cli", args, Map.of()));
        } catch (RuntimeException error) {
            log.warn("es-cli did not answer, the search runs on the cluster itself: {}",
                    error.getMessage());
            return List.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        Matcher matcher = IDS.matcher(printed);
        while (matcher.find()) {
            ids.add(matcher.group().replaceAll("_+$", ""));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> doc = doc(id);
            if (doc == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("idea_id", id);
            row.put("score", 0.0);
            row.put("title", text(doc.get("title")));
            row.put("summary", clip(text(doc.get("summary")), 400));
            row.put("run_version", doc.get("run_version"));
            row.put("evolution_generation", doc.get("evolution_generation"));
            out.add(row);
        }
        return out;
    }

    // ------------------------------------------------------------------ stage 3: the expansion

    /**
     * Expands stored ideas into their detail: each one gets a manifest, its requirements, an action
     * document and a plan of exactly the steps asked for. An idea that already has an expansion is
     * skipped unless replace is true, so a set that was cut short is continued instead of redone, and
     * an idea that fails is reported by id while the ones after it are still written.
     */
    public Map<String, Object> expand(Map<String, Object> body) {
        String prompt = text(body.get("prompt"));
        String fingerprint = text(body.get("promptFingerprint"));
        if (fingerprint.isEmpty() && !prompt.isEmpty()) {
            fingerprint = fingerprint(prompt);
        }
        Integer run = number(body.get("runVersion"));
        Integer generation = number(body.get("generation"));
        List<String> ids = lists(body.get("ids"));
        if (ids.isEmpty()) {
            if (fingerprint.isEmpty()) {
                throw new ApiException(400, "Name the prompt, its fingerprint or the idea ids");
            }
            ids = ideaIds(fingerprint, run, generation, clamp(number(body.get("limit"), 500), 1, 500));
        }
        int steps = clamp(number(body.get("steps"), defaultSteps), 5, 200);
        boolean replace = flag(body.get("replace"));
        String model = text(body.get("model"));
        if (model.isEmpty()) {
            model = ollama.chatModel();
        }
        String conversation = text(body.get("conversation"));
        if (conversation.isEmpty()) {
            conversation = fingerprint.isEmpty() ? "ideas_expand" : "ideas_" + fingerprint;
        }
        String turn = turn();

        List<String> expanded = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        int skipped = 0;
        for (String id : ids) {
            if (!replace && exists("exp_" + id)) {
                skipped++;
                continue;
            }
            Map<String, Object> idea = doc(id);
            if (idea == null) {
                missing.add(id);
                continue;
            }
            try {
                Map<String, Object> detail = plan(idea, steps, model);
                Map<String, Object> stored = new LinkedHashMap<>(detail);
                stored.put("record_type", "expansion");
                stored.put("stage", "expanded");
                stored.put("expansion_id", "exp_" + id);
                stored.put("idea_id", id);
                stored.put("title", text(idea.get("title")));
                stored.put("steps_requested", steps);
                stored.put("plan_steps", ((List<?>) stored.get("plan")).size());
                stored.put("prompt", idea.get("prompt"));
                stored.put("prompt_fingerprint", idea.get("prompt_fingerprint"));
                stored.put("run_version", idea.get("run_version"));
                stored.put("evolution_generation", idea.get("evolution_generation"));
                stored.put("conversation", conversation);
                stored.put("turn", turn);
                stored.put("model", model);
                stored.put("created_at", Instant.now().getEpochSecond());
                file("exp_" + id, stored);
                expanded.add(id);
            } catch (RuntimeException error) {
                log.warn("The idea {} could not be expanded: {}", id, error.getMessage());
                failed.add(id);
            }
        }
        networkLog.write(turn, conversation, "ideas-expand", "", clip(prompt, 400),
                Map.of("expanded", expanded.size(), "skipped", skipped,
                        "missing", missing.size(), "failed", failed.size(), "steps", steps));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("prompt_fingerprint", fingerprint);
        out.put("run_version", run);
        out.put("evolution_generation", generation);
        out.put("steps", steps);
        out.put("requested", ids.size());
        out.put("expanded", expanded.size());
        out.put("skipped", skipped);
        out.put("ids", expanded);
        out.put("missing", missing);
        out.put("failed", failed);
        return out;
    }

    /** One idea's detail: its manifest, its requirements, its action document and its full plan. */
    private Map<String, Object> plan(Map<String, Object> idea, int steps, String model) {
        String title = text(idea.get("title"));
        StringBuilder ask = new StringBuilder();
        ask.append("Project: ").append(title).append('\n');
        ask.append("Partnership: ").append(text(idea.get("partnership"))).append('\n');
        ask.append("Win-win: ").append(text(idea.get("win_win"))).append('\n');
        ask.append("Summary: ").append(text(idea.get("summary"))).append('\n');
        ask.append("Write this project out. The plan must have exactly ").append(steps)
                .append(" points, numbered in order, each one a concrete action.\n");
        ask.append("Answer with one JSON object only: {\"manifest\":\"three sentences on what the "
                + "project is\",\"requirements\":[\"what has to be in place\"],"
                + "\"action_document\":\"the actions in the order they happen\","
                + "\"plan\":[\"point 1\",\"point 2\"]}");
        JsonNode json = json(messages(ask.toString()), model);
        List<String> requirements = strings(json.path("requirements"));
        List<String> points = strings(json.path("plan"));
        if (points.isEmpty()) {
            points = strings(json.path("steps"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("manifest", clip(json.path("manifest").asText(""), 2000));
        out.put("requirements", requirements);
        out.put("action_document", clip(json.path("action_document").asText(""), 4000));
        out.put("plan", completePlan(points, requirements, title, steps));
        return out;
    }

    /** A plan at exactly the length the call asked for, completed from the requirements it states. */
    private static List<String> completePlan(List<String> plan, List<String> requirements,
                                             String title, int steps) {
        List<String> out = new ArrayList<>();
        for (String point : plan) {
            if (out.size() < steps && !out.contains(point)) {
                out.add(point);
            }
        }
        int i = 0;
        while (out.size() < steps && !requirements.isEmpty() && i < requirements.size() * 4) {
            String action = "Put in place: " + requirements.get(i % requirements.size());
            if (!out.contains(action)) {
                out.add(action);
            }
            i++;
        }
        while (out.size() < steps) {
            out.add("Review point " + (out.size() + 1) + " of " + title + " with both partners");
        }
        return out;
    }

    // ------------------------------------------------------------------ reading it back

    /** The records of the pipeline, newest first, filtered by whatever the call names. */
    public Map<String, Object> list(String fingerprint, Integer run, Integer generation,
                                    String recordType, String stage, String ideaId, String query,
                                    Integer limit) {
        List<Object> filter = new ArrayList<>();
        if (recordType != null && !recordType.isBlank()) {
            filter.add(Map.of("term", Map.of("record_type", recordType)));
        }
        if (!blank(fingerprint)) {
            filter.add(Map.of("term", Map.of("prompt_fingerprint", fingerprint)));
        }
        if (run != null) {
            filter.add(Map.of("term", Map.of("run_version", run)));
        }
        if (generation != null) {
            filter.add(Map.of("term", Map.of("evolution_generation", generation)));
        }
        if (!blank(stage)) {
            filter.add(Map.of("term", Map.of("stage", stage)));
        }
        if (!blank(ideaId)) {
            filter.add(Map.of("term", Map.of("idea_id", ideaId)));
        }
        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("filter", filter);
        if (!blank(query)) {
            bool.put("must", List.of(Map.of("multi_match", Map.of("query", query,
                    "fields", List.of("title^2", "summary", "manifest", "query")))));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", clamp(limit == null ? 50 : limit, 1, 500));
        body.put("query", Map.of("bool", bool));
        body.put("sort", List.of(Map.of("created_at", Map.of("order", "desc"))));
        List<Map<String, Object>> data = new ArrayList<>();
        long total = 0;
        try {
            JsonNode answer = es.post("/" + INDEX + "/_search", body);
            total = answer.path("hits").path("total").path("value").asLong(0);
            for (JsonNode hit : answer.path("hits").path("hits")) {
                Map<String, Object> row = source(hit);
                row.put("id", hit.path("_id").asText(""));
                data.add(row);
            }
        } catch (RuntimeException error) {
            log.warn("The pipeline records could not be read: {}", error.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("count", data.size());
        out.put("data", data);
        return out;
    }

    /**
     * Every run version of one prompt, newest first, with its parent lineage, its status and how many
     * ideas and expansions it holds, and the generations those runs belong to.
     */
    public Map<String, Object> versions(String prompt, String fingerprint) {
        String key = blank(fingerprint) && !blank(prompt) ? fingerprint(prompt) : fingerprint;
        if (blank(key)) {
            throw new ApiException(400, "Name the prompt or its fingerprint");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 100);
        body.put("query", Map.of("bool", Map.of("filter", List.of(
                Map.of("term", Map.of("record_type", "run")),
                Map.of("term", Map.of("prompt_fingerprint", key))))));
        body.put("sort", List.of(Map.of("run_version", Map.of("order", "desc"))));
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<Integer, List<Integer>> generations = new LinkedHashMap<>();
        try {
            JsonNode answer = es.post("/" + INDEX + "/_search", body);
            for (JsonNode hit : answer.path("hits").path("hits")) {
                Map<String, Object> row = source(hit);
                int run = hit.path("_source").path("run_version").asInt(0);
                int generation = hit.path("_source").path("evolution_generation").asInt(0);
                row.put("id", hit.path("_id").asText(""));
                row.put("ideas", count(key, run, generation, "idea"));
                row.put("expansions", count(key, run, generation, "expansion"));
                rows.add(row);
                generations.computeIfAbsent(generation, value -> new ArrayList<>()).add(run);
            }
        } catch (RuntimeException error) {
            log.warn("The versions of {} could not be read: {}", key, error.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("prompt_fingerprint", key);
        out.put("versions", rows);
        out.put("generations", generations);
        return out;
    }

    /** One idea with its lineage: the run it belongs to, the searches that found it, its expansion. */
    public Map<String, Object> one(String id) {
        Map<String, Object> idea = doc(id);
        if (idea == null) {
            throw new ApiException(404, "No idea '" + id + "' in " + INDEX);
        }
        Map<String, Object> run = doc(runId(text(idea.get("prompt_fingerprint")),
                number(idea.get("run_version"), 0), number(idea.get("evolution_generation"), 0)));
        List<Map<String, Object>> searches = new ArrayList<>();
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("size", 20);
            body.put("query", Map.of("bool", Map.of("filter", List.of(
                    Map.of("term", Map.of("record_type", "search")),
                    Map.of("term", Map.of("hits.idea_id", id))))));
            body.put("sort", List.of(Map.of("created_at", Map.of("order", "desc"))));
            JsonNode answer = es.post("/" + INDEX + "/_search", body);
            for (JsonNode hit : answer.path("hits").path("hits")) {
                searches.add(source(hit));
            }
        } catch (RuntimeException error) {
            log.debug("The searches of {} could not be read: {}", id, error.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("idea", idea);
        out.put("run", run);
        out.put("searches", searches);
        out.put("expansion", doc("exp_" + id));
        return out;
    }

    // ------------------------------------------------------------------ version counters

    /** The next run version of one prompt: the highest it has used plus one, one when it has none. */
    private int nextRun(String fingerprint) {
        return max("run_version", fingerprint, "run") + 1;
    }

    /** The next evolution generation of one prompt, counted apart from the run version. */
    private int nextGeneration(String fingerprint) {
        return max("evolution_generation", fingerprint, "run") + 1;
    }

    /** The highest value of one numeric field over the records of a prompt, zero when it has none. */
    private int max(String field, String fingerprint, String type) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", 0);
        body.put("query", Map.of("bool", Map.of("filter", List.of(
                Map.of("term", Map.of("prompt_fingerprint", fingerprint)),
                Map.of("term", Map.of("record_type", type))))));
        body.put("aggs", Map.of("top", Map.of("max", Map.of("field", field))));
        try {
            return es.post("/" + INDEX + "/_search", body)
                    .path("aggregations").path("top").path("value").asInt(0);
        } catch (RuntimeException error) {
            log.debug("The {} counter could not be read: {}", field, error.getMessage());
            return 0;
        }
    }

    /** How many records of one type a run holds, zero when the cluster does not answer. */
    private int count(String fingerprint, int run, int generation, String type) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", Map.of("bool", Map.of("filter", List.of(
                Map.of("term", Map.of("record_type", type)),
                Map.of("term", Map.of("prompt_fingerprint", fingerprint)),
                Map.of("term", Map.of("run_version", run)),
                Map.of("term", Map.of("evolution_generation", generation))))));
        try {
            return es.post("/" + INDEX + "/_count", body).path("count").asInt(0);
        } catch (RuntimeException error) {
            return 0;
        }
    }

    /** The idea ids of one run, in the order they were written. */
    private List<String> ideaIds(String fingerprint, Integer run, Integer generation, int limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        List<Object> filter = new ArrayList<>();
        filter.add(Map.of("term", Map.of("record_type", "idea")));
        filter.add(Map.of("term", Map.of("prompt_fingerprint", fingerprint)));
        if (run != null) {
            filter.add(Map.of("term", Map.of("run_version", run)));
        }
        if (generation != null) {
            filter.add(Map.of("term", Map.of("evolution_generation", generation)));
        }
        body.put("size", limit);
        body.put("query", Map.of("bool", Map.of("filter", filter)));
        body.put("sort", List.of(Map.of("index", Map.of("order", "asc"))));
        List<String> out = new ArrayList<>();
        try {
            JsonNode answer = es.post("/" + INDEX + "/_search", body);
            for (JsonNode hit : answer.path("hits").path("hits")) {
                out.add(hit.path("_id").asText(""));
            }
        } catch (RuntimeException error) {
            log.warn("The ideas of {} could not be listed: {}", fingerprint, error.getMessage());
        }
        return out;
    }

    // ------------------------------------------------------------------ records and ids

    /** Writes one record under its own id, replacing what that id held before. */
    private void file(String id, Map<String, Object> doc) {
        es.raw("PUT", "/" + INDEX + "/_doc/" + EsClient.enc(id), doc);
    }

    /** One record by id, or null when it is not stored. */
    private Map<String, Object> doc(String id) {
        if (blank(id)) {
            return null;
        }
        EsClient.EsResponse response = es.raw("GET", "/" + INDEX + "/_doc/" + EsClient.enc(id), null);
        if (response.status() == 404) {
            return null;
        }
        if (!response.ok()) {
            log.debug("The record {} could not be read: {}", id, EsClient.reason(response.body()));
            return null;
        }
        return source(response.body());
    }

    /** Whether one record is stored, without reading it. */
    private boolean exists(String id) {
        EsClient.EsResponse response = es.raw("HEAD", "/" + INDEX + "/_doc/" + EsClient.enc(id), null);
        return response.ok();
    }

    /** The id of the run record of one version of one prompt. */
    static String runId(String fingerprint, int run, int generation) {
        return "run_" + fingerprint + "_v" + run + "_g" + generation;
    }

    /** The id of one idea: its prompt, its run, its generation and its place in the list. */
    static String ideaId(String fingerprint, int run, int generation, int index) {
        return "idea_" + fingerprint + "_v" + run + "_g" + generation + "_" + String.format("%03d", index);
    }

    /**
     * The fingerprint of a prompt: the text folded to lowercase with its runs of space collapsed, so
     * the same request written twice is one prompt and its runs share a counter.
     */
    public static String fingerprint(String prompt) {
        String key = prompt == null ? ""
                : prompt.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        return "fp_" + Integer.toHexString(key.hashCode());
    }

    /** A fresh turn id, so every record of one call is found together in the network log. */
    private static String turn() {
        return "ideas_" + UUID.randomUUID().toString().substring(0, 8);
    }

    // ------------------------------------------------------------------ small helpers

    /** One answer parsed as JSON: the first object of it, fences and prose around it dropped. */
    private JsonNode json(List<Map<String, String>> messages, String model) {
        String content = ollama.chat(messages, model, true);
        int open = content.indexOf('{');
        int close = content.lastIndexOf('}');
        String body = open >= 0 && close > open ? content.substring(open, close + 1) : content;
        try {
            return mapper.readTree(body);
        } catch (Exception error) {
            throw new ApiException(502, "The model did not answer with the JSON the idea pipeline needs");
        }
    }

    private static List<Map<String, String>> messages(String ask) {
        return List.of(Map.of("role", "system", "content", SYSTEM),
                Map.of("role", "user", "content", ask));
    }

    /** One record as a map, whether it arrived as _source or as a bare document. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> source(JsonNode node) {
        JsonNode source = node.has("_source") ? node.path("_source") : node;
        return mapper.convertValue(source, Map.class);
    }

    /** A list of strings out of a JSON array, with any numbering prefix and repeats dropped. */
    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        if (array == null || !array.isArray()) {
            return out;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : array) {
            String value = node.isTextual() ? node.asText()
                    : node.path("text").asText(node.path("point").asText(""));
            String clean = value.trim().replaceFirst("^\\s*\\d+[.)]\\s*", "").trim();
            if (!clean.isEmpty() && seen.add(clean.toLowerCase(Locale.ROOT))) {
                out.add(clean);
            }
        }
        return out;
    }

    /** A list sent as an array or as a comma separated string, without blanks or repeats. */
    static List<String> lists(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                String value = text(item);
                if (!value.isEmpty() && !out.contains(value)) {
                    out.add(value);
                }
            }
            return out;
        }
        for (String part : text(raw).split(",")) {
            String item = part.trim();
            if (!item.isEmpty() && !out.contains(item)) {
                out.add(item);
            }
        }
        return out;
    }

    /** A number sent as a number or as text, null when it is neither. */
    static Integer number(Object value) {
        if (value instanceof Number given) {
            return given.intValue();
        }
        String raw = text(value);
        if (raw.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(raw);
        } catch (NumberFormatException error) {
            return null;
        }
    }

    /** A number, or the fallback when the body names none. */
    private static int number(Object value, int fallback) {
        Integer parsed = number(value);
        return parsed == null ? fallback : parsed;
    }

    /** A body flag: true, "true", 1 or yes all mean yes. */
    private static boolean flag(Object value) {
        if (value instanceof Boolean given) {
            return given;
        }
        String raw = text(value).toLowerCase(Locale.ROOT);
        return raw.equals("true") || raw.equals("1") || raw.equals("yes");
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String clip(String value, int limit) {
        if (value == null) {
            return "";
        }
        String text = value.trim();
        return text.length() <= limit ? text : text.substring(0, limit).trim() + " ...";
    }
}
