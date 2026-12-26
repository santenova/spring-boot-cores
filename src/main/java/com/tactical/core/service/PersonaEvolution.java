package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.Dtos.Persona;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * The genetic layer of the persona network. A genome is three genes: the vital personas the request
 * needs, the moderator that merges their work, and the division of the request into subtasks. Every
 * turn of a conversation with the same persona pool is one generation: the best stored genomes are
 * loaded, two of them are crossed over, the child is mutated with the configured probability, and the
 * child is what the network runs. After the run the genome is scored and written back, so the next
 * turn selects on real outcomes instead of on a guess.
 *
 * The KPI is the collective response length: the characters every persona and the moderator produced
 * for that genome, held against tactical.evolve.target-chars. A run whose collective length is close
 * to the target, over most of its subtasks, scores near 1; a run that produced nothing scores 0, and
 * a run under tactical.evolve.success-at is recorded as a failure. The message count and the tokens
 * are stored beside the score so a genome can be read back and compared.
 *
 * Nothing here is needed by the rest of the service: with tactical.evolve.enabled=false the network
 * drafts and runs its plan exactly as it did before, and this class is never asked for anything.
 */
@Service
public class PersonaEvolution {

    /** Where every genome and its score is kept. */
    public static final String INDEX = "knowledge_network_genomes";

    private static final Logger log = LoggerFactory.getLogger(PersonaEvolution.class);

    /** One step of a genome: the division of the request, and which persona answers it. */
    public record Step(String id, String title, String persona, String mode, List<String> needs) {
    }

    /** One genome with what it last produced: the score, the KPI outcome and the three counters. */
    public record Genome(String id, String fingerprint, List<String> vital, String moderator, List<Step> steps,
                         double score, double best, boolean success, int runs, int messages, int chars,
                         int tokens, long updated) {
    }

    /** What the network is handed for one turn: the genome to run, or nothing when the layer is off. */
    public record Outcome(Genome genome) {
    }

    /** What a run scored once it was recorded: the KPI score and whether it cleared the threshold. */
    public record Scored(double score, boolean success) {
    }

    private final EsClient es;
    private final ObjectMapper mapper;
    private final TelemetryFeed telemetry;
    private final boolean enabled;
    private final int mutation;
    private final int vitalMin;
    private final int vitalMax;
    private final int population;
    private final int elite;
    private final int targetChars;
    private final double successAt;
    private final Random random = new Random();

    /**
     * Reads the settings the layer runs on: enabled, the mutation probability in percent, the smallest
     * and largest number of vital personas, the population size, how many stored genomes are kept as
     * they are, the collective length the KPI aims at and the score a run has to clear to be a success.
     */
    public PersonaEvolution(EsClient es, ObjectMapper mapper, TelemetryFeed telemetry, Environment env) {
        this.es = es;
        this.mapper = mapper;
        this.telemetry = telemetry;
        this.enabled = env.getProperty("tactical.evolve.enabled", Boolean.class, Boolean.TRUE);
        this.mutation = clamp(env.getProperty("tactical.evolve.mutation", Integer.class, 15), 1, 100);
        // a genome never carries fewer than two vital personas: one voice is not a network
        this.vitalMin = Math.max(2, env.getProperty("tactical.evolve.vital-min", Integer.class, 2));
        this.vitalMax = Math.max(this.vitalMin,
                env.getProperty("tactical.evolve.vital-max", Integer.class, 4));
        this.population = Math.max(2, env.getProperty("tactical.evolve.population", Integer.class, 8));
        this.elite = clamp(env.getProperty("tactical.evolve.elite", Integer.class, 2), 1, this.population);
        this.targetChars = Math.max(200, env.getProperty("tactical.evolve.target-chars", Integer.class, 2400));
        this.successAt = Math.min(1.0, Math.max(0.05,
                env.getProperty("tactical.evolve.success-at", Double.class, 0.5)));
    }

    /** Whether the layer takes part in a turn at all. */
    public boolean enabled() {
        return enabled;
    }

    /**
     * The genome this turn runs. The first turn of a pool has nothing stored, so the drafted plan is
     * returned as it is and recorded; after that the stored genomes are the population, two are picked
     * by tournament, crossed over, and the child is mutated with the configured probability. A layer
     * that is off, a drafted plan that is empty or a pool with no persona returns null.
     */
    public Outcome next(String conversation, List<Step> draft, List<Persona> shortlist, int room) {
        if (!enabled || draft == null || draft.isEmpty() || shortlist == null || shortlist.isEmpty()) {
            return null;
        }
        List<String> pool = new ArrayList<>();
        for (Persona persona : shortlist) {
            if (persona != null && persona.id() != null && !persona.id().isBlank()) {
                pool.add(persona.id());
            }
        }
        if (pool.isEmpty()) {
            return null;
        }
        String fingerprint = String.join(",", new TreeSet<>(pool));
        Genome seed = seed(fingerprint, draft, pool);
        List<Genome> stored = load(fingerprint, population);
        if (stored.isEmpty()) {
            return new Outcome(seed);
        }
        List<Genome> candidates = new ArrayList<>();
        for (int i = 0; i < Math.min(elite, stored.size()); i++) {
            candidates.add(stored.get(i));
        }
        candidates.add(seed);
        while (candidates.size() < population) {
            candidates.add(mutate(seed, pool));
        }
        Genome child = crossover(tournament(candidates), tournament(candidates), pool);
        if (random.nextInt(100) < mutation) {
            child = mutate(child, pool);
        }
        return new Outcome(child);
    }

    /**
     * Scores what the genome produced and writes it back: the collective length against the target is
     * the KPI, the message count says how much of the division actually answered, and the score is
     * carried as a running average with the best run kept beside it. The score is returned so the turn
     * can report it, and a write that fails is logged and the turn is not affected.
     */
    public Scored record(Genome genome, int messages, int chars, int tokens) {
        if (!enabled || genome == null || genome.steps().isEmpty()) {
            return null;
        }
        try {
            double score = score(messages, chars, genome.steps().size());
            boolean success = score >= successAt;
            Map<String, Object> previous = document(genome.id());
            int runs = previous == null ? 1 : intOf(previous.get("runs"), 0) + 1;
            double best = previous == null ? score : Math.max(score, doubleOf(previous.get("best"), 0));
            double average = previous == null ? score
                    : ((doubleOf(previous.get("score"), score) * (runs - 1)) + score) / runs;

            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("id", genome.id());
            doc.put("fingerprint", genome.fingerprint());
            doc.put("vital", genome.vital());
            doc.put("moderator", genome.moderator());
            List<Map<String, Object>> steps = new ArrayList<>();
            for (Step step : genome.steps()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", step.id());
                row.put("title", step.title());
                row.put("persona", step.persona());
                row.put("mode", step.mode());
                row.put("needs", step.needs());
                steps.add(row);
            }
            doc.put("steps", steps);
            doc.put("score", Math.round(average * 100.0) / 100.0);
            doc.put("best", Math.round(best * 100.0) / 100.0);
            doc.put("success", success);
            doc.put("runs", runs);
            doc.put("messages", messages);
            doc.put("chars", chars);
            doc.put("tokens", tokens);
            doc.put("targetChars", targetChars);
            doc.put("updated_at", Instant.now().getEpochSecond());
            es.require(es.raw("PUT", "/" + INDEX + "/_doc/" + EsClient.enc(genome.id()) + "?refresh=true", doc),
                    "PUT /" + INDEX + "/_doc/" + genome.id());

            Map<String, Object> event = new LinkedHashMap<>();
            event.put("created", Instant.now().getEpochSecond());
            event.put("kind", "network.genome");
            event.put("genome", genome.id());
            event.put("fingerprint", genome.fingerprint());
            event.put("vital", genome.vital());
            event.put("moderator", genome.moderator());
            event.put("steps", genome.steps().size());
            event.put("messages", messages);
            event.put("chars", chars);
            event.put("tokens", tokens);
            event.put("score", Math.round(score * 100.0) / 100.0);
            event.put("success", success);
            telemetry.publish(event);
            return new Scored(Math.round(score * 100.0) / 100.0, success);
        } catch (RuntimeException error) {
            log.warn("A genome could not be recorded: {}", error.getMessage());
            return null;
        }
    }

    /** The settings the layer runs on, with the genomes stored for one persona pool. */
    public Map<String, Object> list(String fingerprint, int limit) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("object", "network.genomes");
        out.put("enabled", enabled);
        out.put("mutation", mutation);
        out.put("vitalMin", vitalMin);
        out.put("vitalMax", vitalMax);
        out.put("population", population);
        out.put("elite", elite);
        out.put("targetChars", targetChars);
        out.put("successAt", successAt);
        List<Map<String, Object>> data = new ArrayList<>();
        for (Genome genome : load(fingerprint, Math.max(1, limit))) {
            data.add(describe(genome));
        }
        out.put("count", data.size());
        out.put("data", data);
        return out;
    }

    /**
     * The KPI: how close the collective length came to the target, and how much of the division
     * answered. A run that produced nothing is a zero, which is a failure whatever the threshold is.
     */
    private double score(int messages, int chars, int steps) {
        if (chars <= 0 || messages <= 0) {
            return 0.0;
        }
        double length = 1.0 - Math.min(1.0, Math.abs(chars - targetChars) / (double) targetChars);
        double breadth = Math.min(1.0, messages / (double) Math.max(1, steps + 1));
        return Math.round(((length * 0.8) + (breadth * 0.2)) * 100.0) / 100.0;
    }

    /** The drafted plan as the first genome of a pool: its personas, its moderator, its division. */
    private Genome seed(String fingerprint, List<Step> draft, List<String> pool) {
        List<String> vital = new ArrayList<>();
        for (Step step : draft) {
            if (vital.size() >= vitalMax) {
                break;
            }
            if (step.persona() != null && !step.persona().isBlank() && !vital.contains(step.persona())) {
                vital.add(step.persona());
            }
        }
        for (String persona : pool) {
            if (vital.size() >= vitalMin || vital.size() >= vitalMax) {
                break;
            }
            if (!vital.contains(persona)) {
                vital.add(persona);
            }
        }
        String moderator = vital.isEmpty() ? "" : vital.get(0);
        List<Step> steps = new ArrayList<>(draft);
        return new Genome(id(fingerprint, vital, moderator, steps), fingerprint, vital, moderator, steps,
                0.0, 0.0, false, 0, 0, 0, 0, Instant.now().getEpochSecond());
    }

    /** Two parents, one child: the vital lists merged to the cap, the moderator and the division taken. */
    private Genome crossover(Genome first, Genome second, List<String> pool) {
        List<String> vital = new ArrayList<>();
        for (String persona : first.vital()) {
            if (!vital.contains(persona)) {
                vital.add(persona);
            }
        }
        for (String persona : second.vital()) {
            if (vital.size() < vitalMax && !vital.contains(persona)) {
                vital.add(persona);
            }
        }
        String moderator = random.nextBoolean() ? first.moderator() : second.moderator();
        List<Step> steps = new ArrayList<>(random.nextBoolean() ? first.steps() : second.steps());
        return new Genome(id(first.fingerprint(), vital, moderator, steps), first.fingerprint(), vital,
                moderator, steps, 0.0, 0.0, false, 0, 0, 0, 0, Instant.now().getEpochSecond());
    }

    /**
     * One or two mutations of a genome: a persona joins or leaves the vital list inside its bounds, the
     * moderator is swapped, a step is reassigned, split in two or merged with the one behind it.
     */
    private Genome mutate(Genome genome, List<String> pool) {
        List<String> vital = new ArrayList<>(genome.vital());
        String moderator = genome.moderator();
        List<Step> steps = new ArrayList<>(genome.steps());
        int moves = 1 + random.nextInt(2);
        for (int i = 0; i < moves; i++) {
            switch (random.nextInt(6)) {
                case 0 -> {
                    if (vital.size() < vitalMax) {
                        for (String persona : pool) {
                            if (!vital.contains(persona)) {
                                vital.add(persona);
                                break;
                            }
                        }
                    }
                }
                case 1 -> {
                    if (vital.size() > vitalMin) {
                        vital.remove(random.nextInt(vital.size()));
                    }
                }
                case 2 -> {
                    if (!vital.isEmpty()) {
                        moderator = vital.get(random.nextInt(vital.size()));
                    }
                }
                case 3 -> reassign(steps, vital, pool);
                case 4 -> split(steps);
                default -> merge(steps);
            }
        }
        if (vital.isEmpty() && !pool.isEmpty()) {
            vital.add(pool.get(0));
        }
        // top the list back up to its floor, so a genome never runs on fewer vital personas than
        // the minimum however it was crossed, mutated or loaded from an earlier run
        for (String persona : pool) {
            if (vital.size() >= vitalMin || vital.size() >= vitalMax) {
                break;
            }
            if (!vital.contains(persona)) {
                vital.add(persona);
            }
        }
        if (!vital.contains(moderator)) {
            moderator = vital.isEmpty() ? "" : vital.get(0);
        }
        return new Genome(id(genome.fingerprint(), vital, moderator, steps), genome.fingerprint(), vital,
                moderator, steps, genome.score(), genome.best(), genome.success(), genome.runs(),
                genome.messages(), genome.chars(), genome.tokens(), Instant.now().getEpochSecond());
    }

    /** One step answered by another persona, which joins the vital list when there is room. */
    private void reassign(List<Step> steps, List<String> vital, List<String> pool) {
        if (steps.isEmpty() || pool.isEmpty()) {
            return;
        }
        int at = random.nextInt(steps.size());
        String persona = pool.get(random.nextInt(pool.size()));
        Step step = steps.get(at);
        steps.set(at, new Step(step.id(), step.title(), persona, step.mode(), step.needs()));
        if (!vital.contains(persona) && vital.size() < vitalMax) {
            vital.add(persona);
        }
    }

    /** One step becomes two: the division is finer, and nothing that waited on it has to change. */
    private void split(List<Step> steps) {
        if (steps.isEmpty() || steps.size() >= 8) {
            return;
        }
        int at = random.nextInt(steps.size());
        Step step = steps.get(at);
        steps.add(at + 1, new Step(step.id() + "b", step.title() + ", continued", step.persona(),
                step.mode(), List.of()));
    }

    /** Two steps become one: the division is coarser, and every step that waited on the second waits on the first. */
    private void merge(List<Step> steps) {
        if (steps.size() < 2) {
            return;
        }
        int at = random.nextInt(steps.size() - 1);
        Step first = steps.get(at);
        Step second = steps.get(at + 1);
        List<String> needs = new ArrayList<>(first.needs());
        for (String need : second.needs()) {
            if (!need.equals(second.id()) && !needs.contains(need)) {
                needs.add(need);
            }
        }
        steps.set(at, new Step(first.id(), first.title(), first.persona(), first.mode(), needs));
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            if (step.needs().contains(second.id())) {
                List<String> fixed = new ArrayList<>();
                for (String need : step.needs()) {
                    fixed.add(need.equals(second.id()) ? first.id() : need);
                }
                steps.set(i, new Step(step.id(), step.title(), step.persona(), step.mode(), fixed));
            }
        }
        steps.remove(at + 1);
    }

    /** One of three genomes at random, the best of them: a cheap selection that keeps pressure on score. */
    private Genome tournament(List<Genome> candidates) {
        Genome best = candidates.get(random.nextInt(candidates.size()));
        for (int i = 0; i < 2; i++) {
            Genome other = candidates.get(random.nextInt(candidates.size()));
            if (other.score() > best.score()) {
                best = other;
            }
        }
        return best;
    }

    /** The stored genomes of one pool, best score first. An unreadable index reads as an empty pool. */
    @SuppressWarnings("unchecked")
    private List<Genome> load(String fingerprint, int limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", Math.max(1, Math.min(limit * 2, 50)));
        body.put("sort", List.of(Map.of("score", Map.of("order", "desc"))));
        body.put("query", fingerprint == null || fingerprint.isBlank()
                ? Map.of("match_all", Map.of())
                : Map.of("term", Map.of("fingerprint.keyword", fingerprint)));
        EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", body);
        if (response.status() == 404 || !response.ok()) {
            return List.of();
        }
        List<Genome> out = new ArrayList<>();
        for (JsonNode hit : response.body().path("hits").path("hits")) {
            out.add(genome(mapper.convertValue(hit.path("_source"), Map.class)));
        }
        return out;
    }

    /** One stored document of a genome, or null when it was never recorded. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> document(String id) {
        EsClient.EsResponse response = es.raw("GET", "/" + INDEX + "/_doc/" + EsClient.enc(id), null);
        if (!response.ok()) {
            return null;
        }
        JsonNode source = response.body().has("_source") ? response.body().path("_source") : response.body();
        return mapper.convertValue(source, Map.class);
    }

    /** A stored genome read back into the record the layer works with. */
    private static Genome genome(Map<String, Object> source) {
        List<Step> steps = new ArrayList<>();
        Object raw = source.get("steps");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> row) {
                    List<String> needs = new ArrayList<>();
                    Object needsRaw = row.get("needs");
                    if (needsRaw instanceof List<?> values) {
                        for (Object value : values) {
                            needs.add(String.valueOf(value));
                        }
                    }
                    steps.add(new Step(text(row.get("id")), text(row.get("title")), text(row.get("persona")),
                            text(row.get("mode")), needs));
                }
            }
        }
        List<String> vital = new ArrayList<>();
        Object vitalRaw = source.get("vital");
        if (vitalRaw instanceof List<?> values) {
            for (Object value : values) {
                vital.add(String.valueOf(value));
            }
        }
        return new Genome(text(source.get("id")), text(source.get("fingerprint")), vital,
                text(source.get("moderator")), steps, doubleOf(source.get("score"), 0.0),
                doubleOf(source.get("best"), 0.0), Boolean.TRUE.equals(source.get("success")),
                intOf(source.get("runs"), 0), intOf(source.get("messages"), 0),
                intOf(source.get("chars"), 0), intOf(source.get("tokens"), 0),
                (long) doubleOf(source.get("updated_at"), 0.0));
    }

    /** One genome as JSON, for the endpoint that reads the population back. */
    private static Map<String, Object> describe(Genome genome) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", genome.id());
        out.put("fingerprint", genome.fingerprint());
        out.put("vital", genome.vital());
        out.put("moderator", genome.moderator());
        out.put("steps", genome.steps().size());
        out.put("division", genome.steps());
        out.put("score", genome.score());
        out.put("best", genome.best());
        out.put("success", genome.success());
        out.put("runs", genome.runs());
        out.put("messages", genome.messages());
        out.put("chars", genome.chars());
        out.put("tokens", genome.tokens());
        out.put("updated_at", genome.updated());
        return out;
    }

    /** A stable id for a genome, so the same three genes are always the same document. */
    private static String id(String fingerprint, List<String> vital, String moderator, List<Step> steps) {
        StringBuilder key = new StringBuilder(fingerprint).append('|').append(moderator).append('|');
        for (String persona : vital) {
            key.append(persona).append(',');
        }
        for (Step step : steps) {
            key.append('|').append(step.persona()).append(':').append(step.mode()).append(':').append(step.title());
        }
        return "g_" + Integer.toHexString(key.toString().hashCode());
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static int intOf(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static double doubleOf(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }
}
