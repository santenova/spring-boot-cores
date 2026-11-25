package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.Persona;
import com.tactical.core.api.Dtos.RouteCandidate;
import com.tactical.core.api.Dtos.RouteRequest;
import com.tactical.core.api.Dtos.RouteResult;
import com.tactical.core.config.TacticalProperties;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Picks the persona a prompt should be answered by. The prompt is embedded and compared with the
 * persona index first, so a route normally costs one embedding; when that index holds no vector,
 * one completion over a compact catalogue of the registry decides, and a lexical score over the
 * expertise areas is the fallback when the model names nobody. Only imported personas are
 * candidates, so a route never invents a voice that is not in the registry.
 */
@Service
public class PersonaRouter {

    private static final String SYSTEM = """
            You route prompts to the persona that should answer them. Each line of the list names a
            persona and the expertise areas it covers: choose the persona whose expertise areas
            cover what the prompt asks for, and say which areas decided it. Answer with one JSON
            object and nothing else: {"persona":"the id from the list","reason":"one line, why that one"}
            Pick exactly one id from the list you are given, and never invent a persona.""";

    /** Words too common to say anything about a persona; they never score. */
    private static final Set<String> STOP = Set.of("the", "and", "for", "you", "your", "with",
            "that", "this", "from", "how", "what", "why", "who", "are", "was", "will", "can",
            "should", "about", "into", "please", "give", "make", "write", "need", "want", "our",
            "their", "have", "has", "them", "then", "than", "some", "more", "most", "very");

    private final OllamaClient ollama;
    private final PersonaService personas;
    private final PersonaIndexer index;
    private final TacticalProperties props;
    private final ObjectMapper mapper;

    /** Wires the model client, the registry, the persona index, the default model and the reader. */
    public PersonaRouter(OllamaClient ollama, PersonaService personas, PersonaIndexer index,
                         TacticalProperties props, ObjectMapper mapper) {
        this.ollama = ollama;
        this.personas = personas;
        this.index = index;
        this.props = props;
        this.mapper = mapper;
    }

    /**
     * One route. The prompt is embedded and compared with the persona index, which usually decides
     * it on one embedding instead of a completion. Only when that index holds no vector does the
     * model pick from a shortlist, with the words of the prompt deciding if it names nobody.
     */
    public RouteResult route(RouteRequest request) {
        String prompt = request == null ? null : request.prompt();
        if (prompt == null || prompt.isBlank()) {
            throw new ApiException(400, "Send the prompt to route");
        }
        List<Persona> registry = personas.list();
        if (registry.isEmpty()) {
            throw new ApiException(409, "No persona is imported - POST /api/personas/import first");
        }
        String model = request.model() == null || request.model().isBlank()
                ? props.ollama().chatModel()
                : request.model();
        long started = System.currentTimeMillis();
        Persona chosen;
        String reason;
        List<RouteCandidate> alternatives = new ArrayList<>();

        // Vector routing: the prompt is embedded and the persona index is asked for its nearest
        // voices, so a route costs one embedding rather than a whole completion
        List<PersonaIndexer.Match> nearest = index.nearest(prompt, 3);
        List<Persona> similar = resolve(nearest);
        if (!similar.isEmpty()) {
            chosen = similar.get(0);
            reason = "Closest by vector similarity to " + chosen.name() + " ("
                    + similarity(nearest.get(0).score()) + ")";
            for (Persona other : similar) {
                if (alternatives.size() == 2) {
                    break;
                }
                if (!other.id().equals(chosen.id())) {
                    alternatives.add(new RouteCandidate(other.id(), other.name(),
                            "similarity " + similarity(scoreOf(nearest, other.id()))));
                }
            }
        } else {
            // Nothing to compare vectors with: the model picks from the shortlist of the best few
            List<Scored> ranked = ranked(prompt, registry);
            String answer = ollama.chat(messages(prompt, shortlist(ranked)), model, true);
            JsonNode json = parse(answer);
            reason = json == null ? "" : json.path("reason").asText("").trim();
            chosen = personas.find(json == null ? "" : json.path("persona").asText("").trim());
            if (chosen == null) {
                // The model named nobody usable: the prompt's own words decide
                chosen = ranked.isEmpty() || ranked.get(0).score() == 0 ? null : ranked.get(0).persona();
            }
            for (Scored other : ranked) {
                if (chosen != null && other.persona().id().equals(chosen.id())) {
                    continue;
                }
                if (alternatives.size() == 2) {
                    break;
                }
                alternatives.add(new RouteCandidate(other.persona().id(), other.persona().name(),
                        other.persona().category()));
            }
            if (reason.isBlank()) {
                reason = chosen == null
                        ? "No persona in the registry fits this prompt"
                        : "Chosen on the words the prompt shares with " + chosen.name();
            }
        }
        // The id is only half the answer: the prompt is then run in that persona's own voice
        String reply = chosen == null ? null : ollama.chat(turn(prompt, chosen), model, false);
        return new RouteResult(prompt, chosen == null ? null : chosen.id(),
                chosen == null ? null : chosen.name(), reason, alternatives, reply, model,
                System.currentTimeMillis() - started);
    }

    /**
     * The registry personas behind the nearest matches, best first. An id the registry no longer
     * holds is skipped, so a stale index entry can never route to a voice that is gone.
     */
    private List<Persona> resolve(List<PersonaIndexer.Match> matches) {
        List<Persona> out = new ArrayList<>();
        for (PersonaIndexer.Match match : matches) {
            Persona persona = personas.find(match.id());
            if (persona != null) {
                out.add(persona);
            }
        }
        return out;
    }

    /** The similarity a match reported, or zero when its id is not among them. */
    private static double scoreOf(List<PersonaIndexer.Match> matches, String id) {
        for (PersonaIndexer.Match match : matches) {
            if (match.id().equals(id)) {
                return match.score();
            }
        }
        return 0;
    }

    /** A similarity as two decimals, which is what a reader can compare between routes. */
    private static String similarity(double score) {
        return String.format(Locale.ROOT, "%.2f", score);
    }

    /** The system directive, then the catalogue the model chooses from and the prompt itself. */
    private List<Map<String, String>> messages(String prompt, List<Persona> candidates) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(entry("system", SYSTEM));
        messages.add(entry("user", "Personas:\n" + catalogue(candidates) + "\n\nPrompt:\n" + prompt));
        return messages;
    }

    /** The chosen persona's system message (its instructions), then the prompt as the user turn. */
    private static List<Map<String, String>> turn(String prompt, Persona persona) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(entry("system", persona.systemPrompt()));
        messages.add(entry("user", prompt));
        return messages;
    }

    /** The best few by lexical score: what the model gets to choose from, zeros last. */
    private static List<Persona> shortlist(List<Scored> ranked) {
        List<Persona> out = new ArrayList<>();
        for (Scored scored : ranked) {
            if (out.size() == 30) {
                break;
            }
            out.add(scored.persona());
        }
        return out;
    }

    /** One line per persona: the id, the name, the category, the tone and its expertise areas. */
    private static String catalogue(List<Persona> registry) {
        StringBuilder out = new StringBuilder();
        for (Persona persona : registry) {
            out.append("- ").append(persona.id());
            out.append(" | ").append(text(persona.name()));
            if (persona.category() != null && !persona.category().isBlank()) {
                out.append(" | ").append(persona.category().trim());
            }
            if (persona.tone() != null && !persona.tone().isBlank()) {
                out.append(" | tone: ").append(persona.tone().trim());
            }
            if (persona.description() != null && !persona.description().isBlank()) {
                out.append(" | ").append(persona.description().trim());
            }
            Set<String> words = tokens(persona.expertiseAreas());
            if (!words.isEmpty()) {
                out.append(" | expertise: ").append(String.join(", ", words));
            }
            out.append('\n');
        }
        return out.toString();
    }

    /** Every persona with a lexical score, best first; zero means not a single word matched. */
    private static List<Scored> ranked(String prompt, List<Persona> registry) {
        Set<String> words = tokens(prompt);
        List<Scored> scored = new ArrayList<>();
        for (Persona persona : registry) {
            scored.add(new Scored(persona, score(words, persona)));
        }
        scored.sort(Comparator.comparingInt(Scored::score).reversed());
        return scored;
    }

    /** An expertise-area word counts three, the name and category two, the description one. */
    private static int score(Set<String> words, Persona persona) {
        if (words.isEmpty()) {
            return 0;
        }
        String name = lower(persona.name());
        String category = lower(persona.category());
        String description = lower(persona.description());
        Set<String> known = tokens(persona.expertiseAreas());
        int score = 0;
        for (String word : words) {
            if (known.contains(word)) {
                score += 3;
            }
            if (!name.isBlank() && name.contains(word)) {
                score += 2;
            }
            if (!category.isBlank() && category.contains(word)) {
                score += 2;
            }
            if (!description.isBlank() && description.contains(word)) {
                score += 1;
            }
        }
        return score;
    }

    /** The words of the given values, so every expertise area scores word by word. */
    private static Set<String> tokens(List<String> values) {
        Set<String> words = new LinkedHashSet<>();
        addWords(words, values);
        return words;
    }

    /** The words of the given values, lowercased, three letters or more, stop words dropped. */
    private static Set<String> tokens(String... values) {
        Set<String> words = new LinkedHashSet<>();
        addWords(words, Arrays.asList(values));
        return words;
    }

    /** Adds the words of one list of values to the set, skipping anything null. */
    private static void addWords(Set<String> words, List<String> values) {
        if (values == null) {
            return;
        }
        for (String value : values) {
            if (value == null) {
                continue;
            }
            for (String word : value.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
                if (word.length() >= 3 && !STOP.contains(word)) {
                    words.add(word);
                }
            }
        }
    }

    /** Null-safe lowercasing, so a missing field never reaches a comparison as "null". */
    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    /** Null-safe trimmed text, so a missing field never reaches the catalogue as "null". */
    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    /** The JSON object inside the answer, or null when the model did not send one. */
    private JsonNode parse(String answer) {
        int start = answer.indexOf('{');
        int end = answer.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return mapper.readTree(answer.substring(start, end + 1));
        } catch (IOException error) {
            return null;
        }
    }

    /** One message in the OpenAI wire shape, built in order so the JSON stays readable. */
    private static Map<String, String> entry(String role, String content) {
        Map<String, String> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }

    /** One persona and the score its own fields earned for this prompt. */
    private record Scored(Persona persona, int score) {
    }
}
