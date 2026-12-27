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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * The project manifests: a request that asks for win-win situations - a partnership someone could
 * create - is answered with the projects themselves rather than with prose about them. Each project
 * is one manifest: who partners with whom, what each side gains, what has to be in place before it
 * starts, the first moves, and a numbered set of actions in the order they happen, closed by a summary.
 *
 * The shape comes from the request, not from the service: "list 3 win-win situations" is three
 * projects, "a 20 point action document" is twenty actions each, and a request that names neither
 * gets tactical.projects.count and tactical.projects.actions - three and twenty by default. The set
 * is sketched into exactly that many distinct opportunities, each one is written out on its own, and
 * an action list that comes back short is completed rather than published at the wrong length.
 *
 * The subject comes from the request too. Categories and goals arrive either as fields of the request
 * or stated in its text ("categories: tourism, fisheries", "goals: cut plastic intake by half"), and
 * the ones that were given are put in front of every call the service makes - the sketch and each
 * manifest - so the projects are written for that subject rather than for a fixed one. The set that
 * was used is stored on every project, so a manifest says what it was written for. The whole set is
 * filed in knowledge_projects under a stable id derived from the conversation and the title, so the
 * same project written twice in one conversation replaces itself instead of piling up, and every
 * project is also written into the network log under the turn that produced it, beside the request,
 * the plan and the answer.
 */
@Service
public class ProjectManifests {

    /** Where every project manifest is kept. */
    public static final String INDEX = "knowledge_projects";

    private static final Logger log = LoggerFactory.getLogger(ProjectManifests.class);

    /** The asks this service answers: win-win situations, or a manifest asked for by name. */
    private static final Pattern ASKS = Pattern.compile(
            "(?i)\\bwin[- ]win\\b|\\bproject manifest\\b|\\bmanifests?\\b[^.]{0,40}\\bprojects?\\b");

    /** How many projects a request names: "3 win-win situations", "five opportunities" is not read. */
    private static final Pattern PROJECTS = Pattern.compile(
            "(?i)\\b(\\d{1,2})\\s+(?:[a-z-]+\\s+){0,2}?(win[- ]win\\w*|opportunit\\w*|projects?|ideas?|partnerships?)");

    /** How many actions a project carries, when the request names its own number. */
    private static final Pattern STEPS = Pattern.compile(
            "(?i)\\b(\\d{1,3})\\s+(?:point\\s+|item\\s+)?(actions?|steps?|tasks?)");

    /** The categories a request states in its text: "categories: tourism, fisheries". */
    private static final Pattern CATEGORIES = Pattern.compile(
            "(?i)\\bcategories?\\s*[:=]\\s*([^\\n.;]+)");

    /** The goals a request states in its text: "goals: cut plastic intake by half". */
    private static final Pattern GOALS = Pattern.compile(
            "(?i)\\bgoals?\\s*[:=]\\s*([^\\n.;]+)");

    private static final String SYSTEM = "You plan partnerships between two sides and you answer with one "
            + "JSON object only: no prose, no markdown, no code fence.";

    private final OllamaClient ollama;
    private final EsClient es;
    private final ObjectMapper mapper;
    private final NetworkLog networkLog;
    private final int count;
    private final int actionCount;

    /**
     * Wires the model client, the cluster the projects are filed in and the network log they are
     * announced on, with the two defaults a request that names no number gets:
     * tactical.projects.count (three) and tactical.projects.actions (twenty).
     */
    public ProjectManifests(OllamaClient ollama, EsClient es, ObjectMapper mapper, NetworkLog networkLog,
                            Environment env) {
        this.ollama = ollama;
        this.es = es;
        this.mapper = mapper;
        this.networkLog = networkLog;
        this.count = Math.max(1, Math.min(6, env.getProperty("tactical.projects.count", Integer.class, 3)));
        this.actionCount = Math.max(1, Math.min(50,
                env.getProperty("tactical.projects.actions", Integer.class, 20)));
    }

    /**
     * What one request asks for: how many projects, how many actions each, the categories the set
     * covers and the goals it serves, and zero projects when the request asks for none at all. The
     * numbers are read from the request itself - "list 3 win-win situations" is three, "a 20 point
     * action document" is twenty - and a request that names neither gets tactical.projects.count and
     * tactical.projects.actions. The categories and goals are the ones the request was sent with, or
     * the ones it states in its own text; both empty means the request says nothing about its subject
     * and the model reads it from the request itself.
     */
    public record Plan(int projects, int actions, List<String> categories, List<String> goals) {
    }

    /** Whether this request asks for win-win projects, and so is answered with the manifests. */
    public boolean requested(String prompt) {
        return prompt != null && ASKS.matcher(prompt).find();
    }

    /**
     * The shape this request asks for: the counts it names or the configured defaults, framed by the
     * categories and goals it was sent with, or the ones it states in its own text. A request that
     * asks for no projects and names no categories or goals is answered by the network as it always
     * was, with zero projects.
     */
    public Plan wanted(String prompt, List<String> categories, List<String> goals) {
        String text = prompt == null ? "" : prompt;
        List<String> named = stated(CATEGORIES, text);
        List<String> aims = stated(GOALS, text);
        for (String category : clean(categories)) {
            if (!named.contains(category)) {
                named.add(category);
            }
        }
        for (String goal : clean(goals)) {
            if (!aims.contains(goal)) {
                aims.add(goal);
            }
        }
        if (!requested(text) && named.isEmpty() && aims.isEmpty()) {
            return new Plan(0, 0, List.of(), List.of());
        }
        return new Plan(number(PROJECTS, text, count, 1, 6), number(STEPS, text, actionCount, 1, 50),
                named, aims);
    }

    /** One stated list, split on commas and semicolons, empty when the request states none. */
    private static List<String> stated(Pattern pattern, String prompt) {
        List<String> out = new ArrayList<>();
        Matcher matcher = pattern.matcher(prompt);
        if (!matcher.find()) {
            return out;
        }
        for (String part : matcher.group(1).split("[,;/]")) {
            String value = part.trim();
            if (!value.isEmpty() && !out.contains(value)) {
                out.add(value);
            }
        }
        return out;
    }

    /** A list as it was sent, without blanks and repeats, so a field may be sent loosely. */
    private static List<String> clean(List<String> values) {
        List<String> out = new ArrayList<>();
        if (values == null) {
            return out;
        }
        for (String value : values) {
            if (value == null) {
                continue;
            }
            for (String part : value.split("[,;]")) {
                String item = part.trim();
                if (!item.isEmpty() && !out.contains(item)) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    /**
     * The request with its categories and goals in front of it. Every call this service makes reads
     * this text, so a manifest is written for the subject the request names - and a request that
     * states neither is passed through exactly as it arrived.
     */
    private static String frame(String prompt, Plan plan) {
        StringBuilder out = new StringBuilder();
        if (!plan.categories().isEmpty()) {
            out.append("Categories the projects must cover: ")
                    .append(String.join(", ", plan.categories())).append('\n');
        }
        if (!plan.goals().isEmpty()) {
            out.append("Goals every project must serve: ")
                    .append(String.join(", ", plan.goals())).append('\n');
        }
        if (out.length() == 0) {
            return prompt;
        }
        return out.append("\nThe request:\n").append(prompt).toString();
    }

    /** The first number a pattern finds in the request, held inside its bounds, or the fallback. */
    private static int number(Pattern pattern, String prompt, int fallback, int min, int max) {
        Matcher matcher = pattern.matcher(prompt);
        if (!matcher.find()) {
            return fallback;
        }
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(matcher.group(1))));
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    /**
     * The projects of one turn: exactly the count the request asked for, each written out on its own,
     * completed to the action count it asked for, filed in knowledge_projects and written into the
     * network log under the turn. An empty list is returned when the model answers nothing usable, so
     * the turn still closes with the answer the network already produced.
     */
    public List<Map<String, Object>> build(String turn, String conversation, String prompt, String persona,
                                           String model, Plan plan) {
        List<Map<String, Object>> projects = new ArrayList<>();
        Set<String> named = new LinkedHashSet<>();
        // the categories and goals in front of the request, so the sketch and every manifest below
        // are written for the subject this request names instead of for a fixed one
        String framed = frame(prompt, plan);
        List<Map<String, Object>> sketches = sketch(framed, model, plan.projects());
        for (int i = 0; i < sketches.size() && projects.size() < plan.projects(); i++) {
            String title = text(sketches.get(i).get("title"));
            if (title.isEmpty() || !named.add(slug(title))) {
                // an opportunity named twice is one opportunity, so the set stays distinct
                continue;
            }
            String partnership = text(sketches.get(i).get("partnership"));
            Map<String, Object> project = manifest(title, partnership, framed, model, projects.size() + 1,
                    plan.actions());
            if (project == null) {
                // one retry: a manifest that did not parse is asked for again before it is dropped
                project = manifest(title, partnership, framed, model, projects.size() + 1, plan.actions());
            }
            if (project == null) {
                continue;
            }
            // what this project was written for, so the record says it without reading the turn
            project.put("categories", plan.categories());
            project.put("goals", plan.goals());
            store(turn, conversation, persona, model, prompt, project);
            projects.add(project);
        }
        return projects;
    }

    /**
     * The overall summary of the set: one short paragraph on how the projects reinforce each other and
     * one line per project naming its first move. A model that cannot answer leaves the summaries the
     * projects already carry, joined, so the caller always gets a summary.
     */
    public String overall(List<Map<String, Object>> projects, String model) {
        StringBuilder brief = new StringBuilder();
        for (Map<String, Object> project : projects) {
            brief.append("- ").append(text(project.get("title"))).append(": ")
                    .append(text(project.get("win_win"))).append('\n');
        }
        String ask = "These " + projects.size() + " projects are on the table:\n" + brief
                + "\nSummarise them for the person who asked for them. Answer in plain text: one short "
                + "paragraph on how they reinforce each other, then one line per project naming its first "
                + "move. No headings, no JSON, no markdown.";
        try {
            return ollama.chat(plain(ask), model, false).trim();
        } catch (RuntimeException error) {
            log.warn("The overall summary could not be written: {}", error.getMessage());
            StringBuilder fallback = new StringBuilder();
            for (Map<String, Object> project : projects) {
                fallback.append(text(project.get("title"))).append(": ")
                        .append(text(project.get("summary"))).append('\n');
            }
            return fallback.toString().trim();
        }
    }

    /** Every stored project, newest first, in the OpenAI list envelope. */
    public Map<String, Object> list(Integer limit) {
        int size = limit == null || limit <= 0 ? 50 : Math.min(limit, 500);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", size);
        body.put("sort", List.of(Map.of("created_at", Map.of("order", "desc"))));
        body.put("query", Map.of("match_all", Map.of()));
        List<Map<String, Object>> rows = new ArrayList<>();
        long total = 0L;
        EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", body);
        if (response.ok()) {
            total = response.body().path("hits").path("total").path("value").asLong(0);
            for (JsonNode hit : response.body().path("hits").path("hits")) {
                rows.add(source(hit));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("object", "list");
        out.put("index", INDEX);
        out.put("total", total);
        out.put("count", rows.size());
        out.put("data", rows);
        out.put("note", "One row per project: its title, its partnership, its win-win, its requirements, "
                + "its first steps, its actions and its summary, with the categories and goals it was "
                + "written for and the turn it came from.");
        return out;
    }

    /** One project by its id, 404 when it is not stored. */
    public Map<String, Object> get(String id) {
        EsClient.EsResponse response = es.raw("GET", "/" + INDEX + "/_doc/" + EsClient.enc(id), null);
        if (!response.ok()) {
            throw new ApiException(404, "No project " + id + " - GET /api/projects lists the ones that are stored");
        }
        JsonNode source = response.body().has("_source") ? response.body().path("_source") : response.body();
        @SuppressWarnings("unchecked")
        Map<String, Object> stored = mapper.convertValue(source, Map.class);
        return stored;
    }

    /** The three opportunities of a request: a title and who partners with whom, nothing more. */
    private List<Map<String, Object>> sketch(String prompt, String model, int wanted) {
        String ask = "This request asks for partnerships that could be created:\n" + clip(prompt, 4000)
                + "\n\nName exactly " + wanted + " distinct opportunities, each one a real partnership "
                + "between two sides that both gain from it.\n"
                + "Answer with one JSON object only:\n"
                + "{\"projects\":[{\"title\":\"the opportunity in one line\","
                + "\"partnership\":\"who partners with whom\"}]}\n"
                + "Exactly " + wanted + " entries, distinct from each other, no numbering in the title.";
        List<Map<String, Object>> rows = rows(json(ask, model).path("projects"));
        if (rows.size() < wanted) {
            // one repair call: the set is what the request asked for, so a short set is asked for again
            String repair = "The opportunities already named are:\n" + titles(rows)
                    + "\nName exactly " + (wanted - rows.size()) + " more, different from those.\n"
                    + "Answer with one JSON object only: {\"projects\":[{\"title\":\"...\","
                    + "\"partnership\":\"...\"}]}";
            try {
                rows.addAll(rows(json(repair, model).path("projects")));
            } catch (RuntimeException error) {
                log.warn("The missing opportunities could not be asked for: {}", error.getMessage());
            }
        }
        return rows;
    }

    /** One manifest: every field the project carries, with its actions completed to the full set. */
    private Map<String, Object> manifest(String title, String partnership, String prompt, String model, int n,
                                         int actionCount) {
        String ask = "Write one project manifest for this opportunity: " + title
                + (partnership.isEmpty() ? "" : " (" + partnership + ")")
                + ". It answers this request:\n" + clip(prompt, 2000) + "\n\n"
                + "Answer with one JSON object only:\n"
                + "{\"title\":\"the project in one line\",\"partnership\":\"who partners with whom\","
                + "\"win_win\":\"what each side gains, one or two sentences\","
                + "\"requirements\":[\"what has to be in place before it starts\"],"
                + "\"start\":[\"the first moves, in order\"],"
                + "\"actions\":[\"exactly " + actionCount + " concrete actions, in the order they happen\"],"
                + "\"summary\":\"two sentences on what this project is and why both sides say yes\"}\n"
                + "Rules: exactly " + actionCount + " actions, each one short, concrete and doable, no "
                + "numbering prefix, no markdown, no repeats. requirements and start hold three to eight "
                + "items each.";
        JsonNode json;
        try {
            json = json(ask, model);
        } catch (RuntimeException error) {
            log.warn("The manifest for {} could not be written: {}", title, error.getMessage());
            return null;
        }
        String named = text(json.path("title").asText(""));
        String winWin = text(json.path("win_win").asText(""));
        List<String> requirements = lines(json.path("requirements"));
        List<String> start = lines(json.path("start"));
        List<String> actions = complete(text(named.isEmpty() ? title : named), lines(json.path("actions")),
                requirements, start, model, actionCount);
        String summary = text(json.path("summary").asText(""));

        Map<String, Object> project = new LinkedHashMap<>();
        project.put("n", n);
        project.put("title", named.isEmpty() ? title : named);
        project.put("partnership", text(json.path("partnership").asText(partnership)));
        project.put("win_win", winWin);
        project.put("requirements", requirements);
        project.put("start", start);
        project.put("actions", actions);
        project.put("actions_count", actions.size());
        project.put("summary", summary.isEmpty() ? winWin : summary);
        project.put("model", model);
        return project;
    }

    /**
     * The actions of a manifest, as many as the request asked for. A short list is asked for once
     * more, and whatever is still missing is completed from the requirements and the first moves the
     * manifest already states, so a published project always carries its full set.
     */
    private List<String> complete(String title, List<String> actions, List<String> requirements,
                                  List<String> start, String model, int actionCount) {
        List<String> out = new ArrayList<>(actions);
        if (out.size() < actionCount) {
            String ask = "The project \"" + title + "\" already has these actions:\n" + numbered(out)
                    + "\nAdd exactly " + (actionCount - out.size()) + " more, distinct from those, "
                    + "continuing the sequence.\n"
                    + "Answer with one JSON object only: {\"actions\":[\"...\"]}";
            try {
                for (String more : lines(json(ask, model).path("actions"))) {
                    if (out.size() < actionCount && !contains(out, more)) {
                        out.add(more);
                    }
                }
            } catch (RuntimeException error) {
                log.warn("The missing actions of {} could not be asked for: {}", title, error.getMessage());
            }
        }
        List<String> seeds = new ArrayList<>(requirements);
        seeds.addAll(start);
        for (int i = 0; out.size() < actionCount && !seeds.isEmpty() && i < actionCount * 4; i++) {
            String seed = seeds.get(i % seeds.size());
            String action = "Confirm and document: " + seed;
            if (!contains(out, action)) {
                out.add(action);
            }
        }
        while (out.size() < actionCount) {
            out.add("Follow-up step " + (out.size() + 1) + ": review progress on " + title);
        }
        while (out.size() > actionCount) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    /** Files one project in knowledge_projects and announces it in the network log of its turn. */
    private void store(String turn, String conversation, String persona, String model, String prompt,
                       Map<String, Object> project) {
        String id = id(conversation, text(project.get("title")));
        project.put("id", id);
        try {
            Map<String, Object> doc = new LinkedHashMap<>(project);
            doc.put("turn", turn);
            doc.put("conversation", conversation);
            doc.put("persona", persona);
            doc.put("prompt", clip(prompt, 1000));
            doc.put("created_at", Instant.now().getEpochSecond());
            es.raw("PUT", "/" + INDEX + "/_doc/" + EsClient.enc(id), doc);
        } catch (RuntimeException error) {
            log.warn("The project {} could not be filed: {}", id, error.getMessage());
        }
        @SuppressWarnings("unchecked")
        List<String> actions = (List<String>) project.get("actions");
        networkLog.write(turn, conversation, "project", persona, text(project.get("summary")),
                Map.of("projectId", id, "title", text(project.get("title")),
                        "actions", actions == null ? 0 : actions.size(),
                        "win_win", text(project.get("win_win")), "model", model));
    }

    /**
     * A project's stable id: the conversation it was written in and its title, so the same project
     * written twice in one conversation replaces its own record instead of piling up, while the same
     * title in another conversation is a project of its own.
     */
    private static String id(String conversation, String title) {
        String key = text(conversation) + "|" + slug(title);
        return "proj_" + Integer.toHexString(key.hashCode()) + "_" + Integer.toHexString(slug(title).length());
    }

    /** The slug of a title: lowercased words joined by a dash, which the id is derived from. */
    static String slug(String title) {
        String text = title == null ? "" : title.toLowerCase(Locale.ROOT).trim();
        return text.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
    }

    /** One answer parsed as JSON: the first object of it, fences and prose around it dropped. */
    private JsonNode json(String ask, String model) {
        String content = ollama.chat(messages(ask), model, true);
        int open = content.indexOf('{');
        int close = content.lastIndexOf('}');
        String body = open >= 0 && close > open ? content.substring(open, close + 1) : content;
        try {
            return mapper.readTree(body);
        } catch (Exception error) {
            throw new ApiException(502, "The model did not answer with the JSON a project manifest needs");
        }
    }

    private static List<Map<String, String>> messages(String ask) {
        return List.of(Map.of("role", "system", "content", SYSTEM),
                Map.of("role", "user", "content", ask));
    }

    private static List<Map<String, String>> plain(String ask) {
        return List.of(Map.of("role", "system", "content",
                        "You summarise a short set of projects in plain prose and you never answer with JSON."),
                Map.of("role", "user", "content", ask));
    }

    /** The title and partnership of every sketch, read without a JSON tool. */
    private static List<Map<String, Object>> rows(JsonNode array) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (array == null || !array.isArray()) {
            return out;
        }
        for (JsonNode node : array) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("title", text(node.path("title").asText("")));
            row.put("partnership", text(node.path("partnership").asText("")));
            out.add(row);
        }
        return out;
    }

    /** A list of strings out of a JSON array, with any numbering prefix and repeats dropped. */
    private static List<String> lines(JsonNode array) {
        List<String> out = new ArrayList<>();
        if (array == null || !array.isArray()) {
            return out;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : array) {
            String value = node.isTextual() ? node.asText()
                    : node.path("action").asText(node.path("text").asText(""));
            String clean = value.trim().replaceFirst("^\\s*\\d+[.)]\\s*", "").trim();
            if (!clean.isEmpty() && seen.add(clean.toLowerCase(Locale.ROOT))) {
                out.add(clean);
            }
        }
        return out;
    }

    /** Whether a list already carries an action, compared without case or surrounding space. */
    private static boolean contains(List<String> actions, String action) {
        String key = action.toLowerCase(Locale.ROOT).trim();
        for (String existing : actions) {
            if (existing.toLowerCase(Locale.ROOT).trim().equals(key)) {
                return true;
            }
        }
        return false;
    }

    /** A list of actions as one numbered block, for the call that asks for the missing ones. */
    private static String numbered(List<String> actions) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < actions.size(); i++) {
            out.append(i + 1).append(". ").append(actions.get(i)).append('\n');
        }
        return out.toString();
    }

    /** The titles of the sketches so far, one per line. */
    private static String titles(List<Map<String, Object>> rows) {
        StringBuilder out = new StringBuilder();
        for (Map<String, Object> row : rows) {
            out.append("- ").append(text(row.get("title"))).append('\n');
        }
        return out.toString();
    }

    /** One stored project, whether it arrived as _source or as a bare hit. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> source(JsonNode node) {
        JsonNode source = node.has("_source") ? node.path("_source") : node;
        return mapper.convertValue(source, Map.class);
    }

    private static String clip(String value, int limit) {
        if (value == null) {
            return "";
        }
        String text = value.trim();
        return text.length() <= limit ? text : text.substring(0, limit).trim() + " ...";
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
