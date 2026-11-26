package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.Persona;
import com.tactical.core.api.Dtos.RouteCandidate;
import com.tactical.core.api.Dtos.SolutionArea;
import com.tactical.core.config.TacticalProperties;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Ranks the expertise areas of the persona registry against a task. One completion over the
 * areas the registry carries decides the order; the words the task shares with an area decide it
 * when the model answers in prose. Every ranked area keeps the personas that cover it, so the
 * answer names who can do the work as well as which skill it needs.
 */
@Service
public class ExpertiseRanker {

    /** The most areas one prompt carries; a larger registry is trimmed to its closest ones. */
    private static final int CATALOGUE = 160;

    private static final String SYSTEM = """
            You match a task to the expertise areas of a persona registry. Each line of the list
            names one expertise area and the personas that cover it. Rank the areas the task
            actually needs, best first, and say in one line why each one decides it. Answer with
            one JSON object and nothing else:
            {"areas":[{"area":"an area from the list","score":0,"why":"one line"}]}
            Use only areas from the list, never invent one, and return no more than asked for.""";

    /** Words too common to say anything about an area, so they never score. */
    private static final Set<String> STOP = Set.of("the", "and", "for", "you", "your", "with",
            "that", "this", "from", "how", "what", "why", "who", "are", "was", "will", "can",
            "should", "about", "into", "please", "give", "make", "write", "need", "want", "our",
            "their", "have", "has", "them", "then", "than", "some", "more", "most", "very",
            "a", "an", "of", "to", "in", "on", "it", "is", "be", "do", "not");

    /** One rank: the areas in order, and the personas behind them, best first. */
    public record Rank(List<SolutionArea> areas, List<RouteCandidate> personas) {
    }

    private final OllamaClient ollama;
    private final PersonaService personas;
    private final TacticalProperties props;
    private final ObjectMapper mapper;

    /** Wires the model client, the registry, the default model and the JSON reader. */
    public ExpertiseRanker(OllamaClient ollama, PersonaService personas, TacticalProperties props,
                           ObjectMapper mapper) {
        this.ollama = ollama;
        this.personas = personas;
        this.props = props;
        this.mapper = mapper;
    }

    /**
     * The areas the task needs, best first, each with the personas that cover it and the score it
     * was given. An empty registry, or one that carries no expertise area at all, is refused with
     * the import endpoint named instead of answered with an empty list.
     */
    public Rank rank(String task, int top, String model) {
        List<Persona> registry = personas.list();
        if (registry.isEmpty()) {
            throw new ApiException(409, "No persona is imported - POST /api/personas/import first");
        }
        Map<String, List<String>> coverage = new LinkedHashMap<>();
        Map<String, String> labels = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        for (Persona persona : registry) {
            names.put(persona.id(), persona.name() == null || persona.name().isBlank()
                    ? persona.id()
                    : persona.name());
            for (String area : areas(persona)) {
                String key = area.toLowerCase(Locale.ROOT);
                labels.putIfAbsent(key, area);
                List<String> ids = coverage.computeIfAbsent(key, k -> new ArrayList<>());
                if (!ids.contains(persona.id())) {
                    ids.add(persona.id());
                }
            }
        }
        if (coverage.isEmpty()) {
            throw new ApiException(409, "No persona in the registry carries an expertise area - "
                    + "import a registry that does, or define one with expertise_areas");
        }
        List<String> shortlist = catalogue(task, new ArrayList<>(coverage.keySet()));
        String answer = ollama.chat(messages(task, shortlist, coverage, top),
                model == null || model.isBlank() ? props.ollama().chatModel() : model, true);
        List<SolutionArea> ranked = fromModel(answer, coverage, labels, top);
        if (ranked.isEmpty()) {
            ranked = lexical(task, shortlist, coverage, labels, top);
        }
        return new Rank(ranked, candidates(ranked, names));
    }

    /** The areas the model ranked, kept only when the catalogue carried them and capped at top. */
    private List<SolutionArea> fromModel(String answer, Map<String, List<String>> coverage,
                                         Map<String, String> labels, int top) {
        List<SolutionArea> out = new ArrayList<>();
        JsonNode json = parse(answer);
        if (json == null) {
            return out;
        }
        for (JsonNode node : json.path("areas")) {
            String key = node.path("area").asText("").trim().toLowerCase(Locale.ROOT);
            if (!coverage.containsKey(key) || carries(out, labels.get(key))) {
                continue;
            }
            int score = Math.max(0, Math.min(100, node.path("score").asInt(0)));
            out.add(new SolutionArea(labels.get(key), score, coverage.get(key),
                    node.path("why").asText("").trim()));
            if (out.size() == top) {
                break;
            }
        }
        return out;
    }

    /**
     * The order the model could not give: the words the task shares with each area decide, and a
     * registry whose areas share nothing at all is returned in its own order with a score of zero.
     */
    private static List<SolutionArea> lexical(String task, List<String> catalogue,
                                              Map<String, List<String>> coverage,
                                              Map<String, String> labels, int top) {
        Set<String> words = tokens(task);
        List<SolutionArea> out = new ArrayList<>();
        for (String key : catalogue) {
            int shared = overlap(key, words);
            if (shared > 0) {
                out.add(new SolutionArea(labels.get(key), Math.min(100, shared * 20), coverage.get(key),
                        "shares " + shared + " word(s) with the task"));
            }
            if (out.size() == top) {
                break;
            }
        }
        if (out.isEmpty()) {
            for (String key : catalogue.subList(0, Math.min(top, catalogue.size()))) {
                out.add(new SolutionArea(labels.get(key), 0, coverage.get(key), "first in the registry"));
            }
        }
        return out;
    }

    /**
     * The personas behind the ranked areas, best first: every area a persona covers adds its
     * score, and the three highest carry the solution. A name the registry no longer holds falls
     * back to its id, so a stale entry can never break the answer.
     */
    private static List<RouteCandidate> candidates(List<SolutionArea> areas, Map<String, String> names) {
        Map<String, Integer> scores = new LinkedHashMap<>();
        Map<String, List<String>> covered = new LinkedHashMap<>();
        for (SolutionArea area : areas) {
            for (String id : area.personas()) {
                scores.merge(id, area.score(), Integer::sum);
                covered.computeIfAbsent(id, k -> new ArrayList<>()).add(area.area());
            }
        }
        List<String> ordered = new ArrayList<>(scores.keySet());
        ordered.sort(Comparator.comparingInt((String id) -> -scores.get(id)));
        List<RouteCandidate> out = new ArrayList<>();
        for (String id : ordered) {
            if (out.size() == 3) {
                break;
            }
            out.add(new RouteCandidate(id, names.getOrDefault(id, id),
                    "covers " + String.join(", ", covered.get(id))));
        }
        return out;
    }

    /** The areas one prompt carries: the closest to the task first, then the rest in registry order. */
    private static List<String> catalogue(String task, List<String> keys) {
        Set<String> words = tokens(task);
        List<String> ordered = new ArrayList<>(keys);
        ordered.sort(Comparator.comparingInt((String key) -> -overlap(key, words)));
        return ordered.subList(0, Math.min(CATALOGUE, ordered.size()));
    }

    /** How many meaningful words an area shares with the task. */
    private static int overlap(String key, Set<String> words) {
        int shared = 0;
        for (String word : tokens(key)) {
            if (words.contains(word)) {
                shared++;
            }
        }
        return shared;
    }

    /** The system directive, then the task and the areas it may choose from. */
    private static List<Map<String, String>> messages(String task, List<String> catalogue,
                                                      Map<String, List<String>> coverage, int top) {
        StringBuilder lines = new StringBuilder();
        for (String key : catalogue) {
            lines.append("- ").append(key).append(" | personas: ")
                    .append(String.join(", ", coverage.get(key))).append('\n');
        }
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(entry("system", SYSTEM));
        messages.add(entry("user", "Task:\n" + task + "\n\nReturn at most " + top
                + " areas.\n\nAreas:\n" + lines));
        return messages;
    }

    /** The expertise areas a persona carries, blank and repeated entries dropped. */
    private static List<String> areas(Persona persona) {
        List<String> out = new ArrayList<>();
        if (persona.expertiseAreas() == null) {
            return out;
        }
        for (String area : persona.expertiseAreas()) {
            if (area != null && !area.isBlank() && !out.contains(area.trim())) {
                out.add(area.trim());
            }
        }
        return out;
    }

    /** The words of a text that say something: lowercase, three letters or more, no filler. */
    private static Set<String> tokens(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) {
            return out;
        }
        for (String word : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (word.length() >= 3 && !STOP.contains(word)) {
                out.add(word);
            }
        }
        return out;
    }

    /** The answer read as JSON, or null when the model wrote prose instead. */
    private JsonNode parse(String answer) {
        if (answer == null || answer.isBlank()) {
            return null;
        }
        int start = answer.indexOf('{');
        int end = answer.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return mapper.readTree(answer.substring(start, end + 1));
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Whether an area is already in the list, so a repeated one never takes a second slot. */
    private static boolean carries(List<SolutionArea> areas, String label) {
        for (SolutionArea area : areas) {
            if (area.area().equalsIgnoreCase(label)) {
                return true;
            }
        }
        return false;
    }

    /** One chat message, in the shape the client sends. */
    private static Map<String, String> entry(String role, String content) {
        Map<String, String> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }
}
