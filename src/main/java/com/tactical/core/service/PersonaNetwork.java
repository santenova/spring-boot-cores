package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.Persona;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * The persona conversation network: a request that no single context window can hold is planned
 * into subtasks, answered by the personas the plan names, and merged by a coordinator. Four things
 * keep every call inside the budget it was given:
 *
 * 1. the running summary - each turn folds the conversation into one short paragraph, so the oldest
 *    turns are present as meaning rather than as text;
 * 2. retrieval - the turns of the thread that share a term with the request are carried into a
 *    subtask, so a follow-up still sees the sentence it refers to;
 * 3. chunking - a request longer than the chunk size is summarised section by section before it is
 *    planned, so an initial prompt of any length is read;
 * 4. handoffs - each subtask answers into a short structured handoff, and only those handoffs, never
 *    the raw transcript, reach the subtasks that depend on them and the final synthesis.
 *
 * Persona exchanges are published on the telemetry feed as network.handoff and network.turn events,
 * beside the usage records every model call already writes, so nothing about the network ever lands
 * in the stored conversation messages.
 *
 * Which personas are vital, who moderates the merge and how the request is divided is evolved by
 * PersonaEvolution, a layer kept apart from this one: it is asked for a genome before the waves run
 * and handed the outcome after the merge, and with tactical.evolve.enabled=false it answers nothing
 * and the drafted plan runs exactly as it would without it.
 */
@Service
public class PersonaNetwork {

    /** The index the running summary, the last plan and the last handoffs of a conversation live in. */
    public static final String STATE_INDEX = "knowledge_network_state";

    /** One step of the plan: what it is, which persona answers it, and what it waits for. */
    public record Subtask(String id, String title, String persona, String mode, List<String> needs) {
    }

    /** One persona exchange: who produced it, who reads it next, and the short text it leaves. */
    public record Handoff(String from, String to, String subtask, String summary, int chars, long ms) {
    }

    /** One timed phase of a turn: what it was, how long it took and what it produced. */
    public record Segment(String name, long ms, int chars) {
    }

    /** One persona answer with the time that call took, so the turn can report its segments. */
    private record Timed(String answer, long ms) {
    }

    /**
     * One completed turn: the answer, the trace behind it, the bounded context it was built from, the
     * time each phase took and, when the same request was through the network before, how it performed
     * then.
     */
    public record Result(String answer, String conversation, String persona, String personaName, String reason,
                         String summary, String model, int chunks, int contextChars, int budgetChars, long tookMs,
                         List<String> personas, List<Subtask> plan, List<Handoff> handoffs, List<Segment> segments,
                         String promptKey, NetworkHistory.Previous previous) {
    }

    private final OllamaClient ollama;
    private final PersonaService personas;
    private final PersonaIndexer index;
    private final TelemetryFeed telemetry;
    private final EsClient es;
    private final ObjectMapper mapper;
    private final PersonaEvolution evolution;
    private final NetworkHistory history;
    private final int budgetChars;
    private final int chunkChars;
    private final int maxPersonas;
    private final int maxSubtasks;
    private final int handoffChars;

    /**
     * Wires the model client, the registry and its index, the telemetry feed and the store, with the
     * bounds the network is held to: tactical.network.budget-chars is the size of one assembled call,
     * chunk-chars the size a request is cut into, max-personas how many voices one plan may use,
     * max-subtasks how many steps it may take and handoff-chars how long one handoff may be.
     */
    public PersonaNetwork(OllamaClient ollama, PersonaService personas, PersonaIndexer index,
                          TelemetryFeed telemetry, EsClient es, ObjectMapper mapper,
                          PersonaEvolution evolution, NetworkHistory history, Environment env) {
        this.ollama = ollama;
        this.personas = personas;
        this.index = index;
        this.telemetry = telemetry;
        this.es = es;
        this.mapper = mapper;
        this.evolution = evolution;
        this.history = history;
        this.budgetChars = Math.max(1200,
                env.getProperty("tactical.network.budget-chars", Integer.class, 6000));
        this.chunkChars = Math.max(600,
                env.getProperty("tactical.network.chunk-chars", Integer.class, 4000));
        this.maxPersonas = Math.max(1,
                env.getProperty("tactical.network.max-personas", Integer.class, 4));
        this.maxSubtasks = Math.max(1,
                env.getProperty("tactical.network.max-subtasks", Integer.class, 6));
        this.handoffChars = Math.max(200,
                env.getProperty("tactical.network.handoff-chars", Integer.class, 1200));
    }

    /**
     * One turn through the network. The thread is what the conversation already holds, so the last
     * user turn is the request; null is returned when that turn is not the user's, exactly as the
     * single-voice chat answers nothing in that case. budget and chunkSize override the configured
     * bounds for this call only.
     */
    public Result answer(String conversationId, List<Map<String, Object>> thread, String explicit,
                         String model, Integer budget, Integer chunkSize) {
        long started = System.currentTimeMillis();
        String prompt = lastUser(thread);
        if (prompt == null) {
            return null;
        }
        String conversation = conversationId == null || conversationId.isBlank()
                ? "net_" + UUID.randomUUID().toString().replace("-", "") : conversationId;
        String chosenModel = model == null || model.isBlank() ? ollama.chatModel() : model;
        int room = budget == null || budget <= 0 ? budgetChars : budget;
        int size = chunkSize == null || chunkSize <= 0 ? chunkChars : chunkSize;
        String promptKey = NetworkHistory.key(prompt);
        // every phase of the turn is timed, so the answer says where the time went
        List<Segment> segments = new ArrayList<>();

        // 1. the request itself, chunked and summarised when it is longer than one section
        long mark = System.nanoTime();
        String summary = str(state(conversation).get("summary"));
        segments.add(new Segment("context", millis(mark), summary.length()));

        mark = System.nanoTime();
        List<String> chunks = chunks(prompt, size);
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            parts.add(chunks.size() == 1 ? chunks.get(i)
                    : summarise(chunks.get(i), chosenModel, "section " + (i + 1) + " of " + chunks.size()));
        }
        String request = String.join("\n\n", parts);
        segments.add(new Segment("chunking", millis(mark), request.length()));

        // 2. the required personas, then the plan they are chosen from
        mark = System.nanoTime();
        List<Persona> shortlist = shortlist(prompt, explicit);
        segments.add(new Segment("selection", millis(mark), shortlist.size()));

        mark = System.nanoTime();
        List<Subtask> plan = plan(request, summary, shortlist, chosenModel);
        segments.add(new Segment("plan", millis(mark), plan.size()));

        // 2b. the genetic layer: it evolves the vital personas, the moderator and the division over the
        //     turns that share a persona pool, and hands back the genome this turn runs. With it off,
        //     the drafted plan runs as it is and nothing below changes.
        mark = System.nanoTime();
        PersonaEvolution.Outcome evolved = evolution.next(conversation, steps(plan), shortlist, room);
        PersonaEvolution.Genome genome = evolved == null ? null : evolved.genome();
        if (genome != null && !genome.steps().isEmpty()) {
            plan = subtasks(genome.steps());
        }
        Persona moderator = genome == null ? null : personaOf(genome.moderator(), shortlist);
        segments.add(new Segment("evolution", millis(mark), plan.size()));

        // 3. the waves: everything whose needs are met runs together, in parallel or in sequence
        Map<String, Handoff> handoffs = new LinkedHashMap<>();
        Map<String, String> done = new LinkedHashMap<>();
        Set<String> used = new LinkedHashSet<>();
        int producedChars = 0;
        int producedMessages = 0;
        List<Subtask> pending = new ArrayList<>(plan);
        while (!pending.isEmpty()) {
            List<Subtask> wave = new ArrayList<>();
            for (Subtask task : pending) {
                if (ready(task, done)) {
                    wave.add(task);
                }
            }
            if (wave.isEmpty()) {
                // a dependency the plan never named: the first task runs on its own rather than stall
                wave.add(pending.get(0));
            }
            List<List<Map<String, String>>> contexts = new ArrayList<>();
            for (Subtask task : wave) {
                contexts.add(context(task, shortlist, summary, request, thread, prompt, handoffs, room));
            }
            boolean parallel = wave.size() > 1
                    && wave.stream().anyMatch(task -> "parallel".equals(task.mode()));
            List<Timed> answers = run(contexts, chosenModel, parallel);
            for (int i = 0; i < wave.size(); i++) {
                Subtask task = wave.get(i);
                Timed timed = answers.get(i);
                String produced = timed.answer();
                producedChars += produced.length();
                producedMessages++;
                segments.add(new Segment("persona " + task.persona(), timed.ms(), produced.length()));
                pending.remove(task);
                done.put(task.id(), produced);
                used.add(task.persona());
                Handoff handoff = new Handoff(task.persona(), next(plan, task), task.title(),
                        clip(produced, handoffChars), produced.length(), 0L);
                handoffs.put(task.id(), handoff);
                publish(conversation, "handoff", handoff);
            }
        }

        // 4. the coordinator merges the handoffs, then the turn is folded into the running summary
        mark = System.nanoTime();
        String answer = synthesise(request, summary, handoffs, chosenModel, room, moderator);
        segments.add(new Segment("synthesis", millis(mark), answer.length()));

        mark = System.nanoTime();
        String folded = summarise(summary.isBlank()
                        ? prompt + "\n\n" + answer
                        : summary + "\n\nUser: " + prompt + "\n\nNetwork: " + answer,
                chosenModel, "the running summary of the conversation");
        segments.add(new Segment("summary", millis(mark), folded.length()));

        mark = System.nanoTime();
        int contextChars = request.length() + summary.length() + handoffs.size() * handoffChars;
        save(conversation, folded, plan, handoffs, used, chunks.size());
        segments.add(new Segment("state", millis(mark), 0));

        // the genome is scored on what the network collectively produced, and stored for the next turn
        producedChars += answer.length();
        producedMessages++;
        int producedTokens = Math.max(1, producedChars / 4);
        mark = System.nanoTime();
        PersonaEvolution.Scored scored = evolution.record(genome, producedMessages, producedChars, producedTokens);
        segments.add(new Segment("scoring", millis(mark), 0));

        // the same request may have been through the network before: what it cost and produced then
        mark = System.nanoTime();
        NetworkHistory.Previous previous = history.previous(promptKey);
        segments.add(new Segment("history", millis(mark), 0));

        Persona lead = leadPersona(explicit, plan, shortlist);
        long tookMs = System.currentTimeMillis() - started;
        Result result = new Result(answer, conversation, lead == null ? null : lead.id(),
                lead == null ? null : lead.name(),
                "a network of " + used.size() + " personas over " + plan.size() + " subtasks",
                folded, chosenModel, chunks.size(), contextChars, room, tookMs, new ArrayList<>(used), plan,
                new ArrayList<>(handoffs.values()), segments, promptKey, previous);
        publishTurn(result, scored);

        Map<String, Object> turn = new LinkedHashMap<>();
        turn.put("conversation", conversation);
        turn.put("personas", result.personas());
        turn.put("subtasks", plan.size());
        turn.put("handoffs", handoffs.size());
        turn.put("chunks", chunks.size());
        turn.put("contextChars", contextChars);
        turn.put("budgetChars", room);
        turn.put("tookMs", tookMs);
        turn.put("model", chosenModel);
        turn.put("chars", producedChars);
        turn.put("messages", producedMessages);
        turn.put("tokens", producedTokens);
        turn.put("genome", genome == null ? null : genome.id());
        turn.put("score", scored == null ? 0.0 : scored.score());
        turn.put("success", scored != null && scored.success());
        turn.put("segments", segmentRows(segments));
        history.record(promptKey, prompt, turn);
        return result;
    }

    /** The stored state of one conversation: its summary, the last plan and the last handoffs. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> state(String conversation) {
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("object", "network.state");
        empty.put("conversation", conversation);
        empty.put("summary", "");
        empty.put("personas", List.of());
        empty.put("plan", List.of());
        empty.put("handoffs", List.of());
        if (conversation == null || conversation.isBlank()) {
            return empty;
        }
        EsClient.EsResponse response = es.raw("GET", path(conversation), null);
        if (!response.ok()) {
            return empty;
        }
        JsonNode source = response.body().has("_source") ? response.body().path("_source") : response.body();
        Map<String, Object> stored = mapper.convertValue(source, Map.class);
        stored.put("object", "network.state");
        stored.putIfAbsent("conversation", conversation);
        stored.putIfAbsent("summary", "");
        stored.putIfAbsent("personas", List.of());
        stored.putIfAbsent("plan", List.of());
        stored.putIfAbsent("handoffs", List.of());
        return stored;
    }

    /** One turn as JSON: the answer, the plan, the handoffs and the context the turn was built from. */
    public static Map<String, Object> describe(Result result) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("object", "network.turn");
        out.put("conversation", result.conversation());
        out.put("answer", result.answer());
        out.put("persona", result.persona());
        out.put("persona_name", result.personaName());
        out.put("reason", result.reason());
        out.put("model", result.model());
        out.put("personas", result.personas());
        out.put("chunks", result.chunks());
        out.put("contextChars", result.contextChars());
        out.put("budgetChars", result.budgetChars());
        out.put("tookMs", result.tookMs());
        out.put("summary", result.summary());
        out.put("promptKey", result.promptKey());
        out.put("previouslyProcessed", result.previous() != null);
        out.put("previous", result.previous() == null ? null : previous(result.previous()));
        out.put("segments", segmentRows(result.segments()));
        out.put("segmentTotalMs", segmentTotal(result.segments()));
        List<Map<String, Object>> plan = new ArrayList<>();
        for (Subtask task : result.plan()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", task.id());
            row.put("title", task.title());
            row.put("persona", task.persona());
            row.put("mode", task.mode());
            row.put("needs", task.needs());
            plan.add(row);
        }
        out.put("plan", plan);
        List<Map<String, Object>> handoffs = new ArrayList<>();
        for (Handoff handoff : result.handoffs()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("from", handoff.from());
            row.put("to", handoff.to());
            row.put("subtask", handoff.subtask());
            row.put("summary", handoff.summary());
            row.put("chars", handoff.chars());
            handoffs.add(row);
        }
        out.put("handoffs", handoffs);
        return out;
    }

    /** The personas a plan may use: the one named outright, then the nearest the index holds. */
    private List<Persona> shortlist(String prompt, String explicit) {
        List<Persona> out = new ArrayList<>();
        if (explicit != null && !explicit.isBlank()) {
            out.add(personas.require(explicit));
        }
        for (PersonaIndexer.Match match : index.nearest(prompt, Math.max(2, maxPersonas * 2))) {
            Persona found = personas.find(match.id());
            if (found != null && out.stream().noneMatch(known -> known.id().equals(found.id()))) {
                out.add(found);
            }
        }
        if (out.isEmpty()) {
            Persona fallback = personas.defaultPersona();
            if (fallback != null) {
                out.add(fallback);
            }
        }
        return out.size() > maxPersonas * 2 ? new ArrayList<>(out.subList(0, maxPersonas * 2)) : out;
    }

    /**
     * The plan: one JSON-mode call over the request, the running summary and the personas available.
     * A model that answers prose instead of JSON still produces a plan - one subtask in the nearest
     * persona - so a turn is never lost to an unreadable answer.
     */
    private List<Subtask> plan(String request, String summary, List<Persona> shortlist, String model) {
        StringBuilder user = new StringBuilder();
        user.append("The request the network must answer:\n").append(clip(request, budgetChars / 2)).append("\n\n");
        if (!summary.isBlank()) {
            user.append("The conversation so far, summarised:\n").append(clip(summary, budgetChars / 4)).append("\n\n");
        }
        user.append("The personas available to you, the first one required:\n");
        for (Persona persona : shortlist) {
            user.append("- ").append(persona.id()).append(": ").append(areas(persona)).append('\n');
        }
        user.append("\nBreak the request into at most ").append(maxSubtasks)
                .append(" subtasks, each answered by one persona from that list, using at most ")
                .append(maxPersonas).append(" personas. A subtask that can be answered on its own takes")
                .append(" mode parallel and no needs; one that reads another subtask takes mode sequence")
                .append(" and the ids it waits for in needs.\n");
        user.append("Answer with JSON only, no prose and no fence: {\"subtasks\":[{\"id\":\"t1\",")
                .append("\"title\":\"what this step produces\",\"persona\":\"an id from the list\",")
                .append("\"mode\":\"parallel\",\"needs\":[]}]}");
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content",
                "You are the coordinator of a network of personas. You split a request into the "
                        + "smallest set of subtasks that answers it, and you never invent a persona."));
        messages.add(Map.of("role", "user", "content", user.toString()));

        JsonNode parsed = readJson(ollama.chat(messages, model, true));
        List<Subtask> out = new ArrayList<>();
        if (parsed != null) {
            int position = 0;
            for (JsonNode row : parsed.path("subtasks")) {
                String title = row.path("title").asText("").trim();
                if (title.isEmpty()) {
                    continue;
                }
                position++;
                String id = row.path("id").asText("t" + position).trim();
                List<String> needs = new ArrayList<>();
                for (JsonNode need : row.path("needs")) {
                    needs.add(need.asText(""));
                }
                out.add(new Subtask(id.isEmpty() ? "t" + position : id, clip(title, 200),
                        known(row.path("persona").asText("").trim(), shortlist),
                        row.path("mode").asText("sequence").trim(), needs));
                if (out.size() >= maxSubtasks) {
                    break;
                }
            }
        }
        if (out.isEmpty()) {
            Persona only = shortlist.isEmpty() ? personas.defaultPersona() : shortlist.get(0);
            out.add(new Subtask("t1", clip(request, 160), only == null ? "" : only.id(),
                    "single", List.of()));
        }
        return out;
    }

    /** One subtask as the model reads it: its voice, the summary, the retrieved turns and the handoffs. */
    private List<Map<String, String>> context(Subtask task, List<Persona> shortlist, String summary,
                                              String request, List<Map<String, Object>> thread, String prompt,
                                              Map<String, Handoff> handoffs, int room) {
        StringBuilder user = new StringBuilder();
        user.append("You are one voice of a network of personas answering a request together.\n");
        user.append("Produce your subtask only; the coordinator merges the answers.\n\n");
        if (!summary.isBlank()) {
            user.append("The conversation so far, summarised:\n").append(clip(summary, room / 5)).append("\n\n");
        }
        List<String> earlier = relevant(thread, prompt, 4);
        if (!earlier.isEmpty()) {
            user.append("Earlier turns that matter to this step:\n");
            for (String line : earlier) {
                user.append("- ").append(line).append('\n');
            }
            user.append('\n');
        }
        List<Handoff> incoming = new ArrayList<>();
        for (String need : task.needs()) {
            Handoff handoff = handoffs.get(need);
            if (handoff != null) {
                incoming.add(handoff);
            }
        }
        if (!incoming.isEmpty()) {
            user.append("What the network produced for the steps this one reads:\n");
            for (Handoff handoff : incoming) {
                user.append("- ").append(handoff.from()).append(" on ").append(handoff.subtask())
                        .append(": ").append(handoff.summary()).append('\n');
            }
            user.append('\n');
        }
        user.append("Your subtask: ").append(task.title()).append("\n\n");
        user.append("The request, as the network received it:\n").append(clip(request, room / 2)).append("\n\n");
        user.append("Answer in at most ").append(Math.max(120, room / 12))
                .append(" words, with the facts, names and figures your step produces.");

        List<Map<String, String>> messages = new ArrayList<>();
        Persona persona = personaOf(task.persona(), shortlist);
        String directive = instruction(persona);
        if (!directive.isBlank()) {
            messages.add(Map.of("role", "system", "content", directive));
        }
        messages.add(Map.of("role", "user", "content", user.toString()));
        return messages;
    }

    /**
     * The coordinator's merge: the request, the summary and every handoff, inside the budget, in the
     * voice of the moderator the genetic layer chose when it chose one.
     */
    private String synthesise(String request, String summary, Map<String, Handoff> handoffs,
                              String model, int room, Persona moderator) {
        StringBuilder user = new StringBuilder();
        user.append("The request:\n").append(clip(request, room / 2)).append("\n\n");
        if (!summary.isBlank()) {
            user.append("The conversation so far, summarised:\n").append(clip(summary, room / 4)).append("\n\n");
        }
        if (!handoffs.isEmpty()) {
            user.append("What the network produced:\n");
            for (Handoff handoff : handoffs.values()) {
                user.append("- ").append(handoff.from()).append(" on ").append(handoff.subtask())
                        .append(": ").append(handoff.summary()).append('\n');
            }
            user.append('\n');
        }
        user.append("Write the single answer the user receives: complete, in the voice the request asks ")
                .append("for, with nothing about the network or its steps in it.");
        String system = "You are the coordinator of a network of personas. You merge their work into "
                + "one answer and never mention the subtasks behind it.";
        String directive = instruction(moderator);
        if (!directive.isBlank()) {
            system = system + " Write the merged answer in this voice: " + directive;
        }
        List<Map<String, String>> messages = List.of(
                Map.of("role", "system", "content", system),
                Map.of("role", "user", "content", user.toString()));
        return ollama.chat(messages, model, false).trim();
    }

    /** One compression call: the text, or the running summary, folded into something short. */
    private String summarise(String text, String model, String label) {
        if (text == null || text.isBlank()) {
            return "";
        }
        List<Map<String, String>> messages = List.of(
                Map.of("role", "system", "content",
                        "You compress text for a bounded context window. Keep names, numbers, "
                                + "decisions and open questions. No preamble, no heading."),
                Map.of("role", "user", "content", "Summarise " + label + " in at most "
                        + Math.max(120, handoffChars) + " characters:\n\n" + clip(text, chunkChars * 2)));
        return ollama.chat(messages, model, false).trim();
    }

    /** The contexts of one wave, answered together when the plan says parallel and in order otherwise. */
    private List<Timed> run(List<List<Map<String, String>>> contexts, String model, boolean parallel) {
        List<Timed> answers = new ArrayList<>();
        if (!parallel) {
            for (List<Map<String, String>> messages : contexts) {
                long mark = System.nanoTime();
                String answer = ollama.chat(messages, model, false);
                answers.add(new Timed(answer, millis(mark)));
            }
            return answers;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, contexts.size()));
        try {
            List<Future<Timed>> futures = new ArrayList<>();
            for (List<Map<String, String>> messages : contexts) {
                futures.add(pool.submit(() -> {
                    long mark = System.nanoTime();
                    String answer = ollama.chat(messages, model, false);
                    return new Timed(answer, millis(mark));
                }));
            }
            for (Future<Timed> future : futures) {
                answers.add(future.get(300, TimeUnit.SECONDS));
            }
        } catch (Exception error) {
            throw new ApiException(502, "A persona in the network could not answer: " + error.getMessage());
        } finally {
            pool.shutdownNow();
        }
        return answers;
    }

    /** The turns of the thread that share a term with the request, best first, cut to a line each. */
    private static List<String> relevant(List<Map<String, Object>> thread, String prompt, int limit) {
        if (thread == null || thread.size() < 2) {
            return List.of();
        }
        List<String> terms = Keywords.top(prompt, 12);
        List<String> picked = new ArrayList<>();
        List<Integer> scores = new ArrayList<>();
        for (int i = 0; i < thread.size() - 1; i++) {
            String line = str(thread.get(i).get("content"));
            if (line.isBlank()) {
                continue;
            }
            String lower = line.toLowerCase(Locale.ROOT);
            int score = 0;
            for (String term : terms) {
                if (lower.contains(term.toLowerCase(Locale.ROOT))) {
                    score++;
                }
            }
            if (score == 0) {
                continue;
            }
            String role = str(thread.get(i).get("role"));
            String entry = (role.isEmpty() ? "user" : role) + ": " + clip(line, 400);
            int at = picked.size();
            while (at > 0 && scores.get(at - 1) < score) {
                at--;
            }
            picked.add(at, entry);
            scores.add(at, score);
        }
        return picked.size() > limit ? new ArrayList<>(picked.subList(0, limit)) : picked;
    }

    /** The request cut on a paragraph, a sentence or a word boundary, whichever comes last. */
    static List<String> chunks(String text, int size) {
        List<String> out = new ArrayList<>();
        String rest = text == null ? "" : text.trim();
        while (rest.length() > size) {
            int cut = rest.lastIndexOf("\n\n", size);
            if (cut < size / 2) {
                cut = rest.lastIndexOf(". ", size);
            }
            if (cut < size / 2) {
                cut = rest.lastIndexOf(' ', size);
            }
            if (cut < 1) {
                cut = size;
            }
            out.add(rest.substring(0, cut).trim());
            rest = rest.substring(cut).trim();
        }
        if (!rest.isEmpty()) {
            out.add(rest);
        }
        return out;
    }

    /** Writes the state of one conversation: the folded summary, the plan and the handoffs. */
    private void save(String conversation, String summary, List<Subtask> plan, Map<String, Handoff> handoffs,
                      Set<String> used, int chunks) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("conversation", conversation);
        doc.put("summary", summary);
        doc.put("personas", new ArrayList<>(used));
        doc.put("chunks", chunks);
        doc.put("updated_at", Instant.now().getEpochSecond());
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Subtask task : plan) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", task.id());
            row.put("title", task.title());
            row.put("persona", task.persona());
            row.put("mode", task.mode());
            row.put("needs", task.needs());
            steps.add(row);
        }
        doc.put("plan", steps);
        List<Map<String, Object>> exchanges = new ArrayList<>();
        for (Handoff handoff : handoffs.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("from", handoff.from());
            row.put("to", handoff.to());
            row.put("subtask", handoff.subtask());
            row.put("summary", handoff.summary());
            row.put("chars", handoff.chars());
            exchanges.add(row);
        }
        doc.put("handoffs", exchanges);
        es.require(es.raw("PUT", path(conversation) + "?refresh=true", doc), "PUT " + path(conversation));
    }

    /** One persona exchange on the telemetry feed, told apart from a usage record by its kind. */
    private void publish(String conversation, String kind, Handoff handoff) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("created", Instant.now().getEpochSecond());
        event.put("kind", "network." + kind);
        event.put("conversation", conversation);
        event.put("from", handoff.from());
        event.put("to", handoff.to());
        event.put("subtask", handoff.subtask());
        event.put("chars", handoff.chars());
        telemetry.publish(event);
    }

    /**
     * One completed turn on the same feed: what it cost in context, how long it took, the score the
     * genetic layer gave it and, when the same request came through before, what that run cost and
     * produced - so a subscriber sees a repeat request against its own history.
     */
    private void publishTurn(Result result, PersonaEvolution.Scored scored) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("created", Instant.now().getEpochSecond());
        event.put("kind", "network.turn");
        event.put("conversation", result.conversation());
        event.put("promptKey", result.promptKey());
        event.put("personas", result.personas());
        event.put("subtasks", result.plan().size());
        event.put("chunks", result.chunks());
        event.put("contextChars", result.contextChars());
        event.put("tookMs", result.tookMs());
        event.put("model", result.model());
        event.put("score", scored == null ? 0.0 : scored.score());
        event.put("success", scored != null && scored.success());
        event.put("segments", segmentRows(result.segments()));
        event.put("segmentTotalMs", segmentTotal(result.segments()));
        NetworkHistory.Previous previous = result.previous();
        event.put("previouslyProcessed", previous != null);
        if (previous != null) {
            event.put("previousRuns", previous.runs());
            event.put("previousTookMs", previous.lastTookMs());
            event.put("previousBestTookMs", previous.bestTookMs());
            event.put("previousChars", previous.lastChars());
            event.put("previousTokens", previous.lastTokens());
            event.put("previousScore", previous.lastScore());
            event.put("previousSuccess", previous.lastSuccess());
        }
        telemetry.publish(event);
    }

    /** How a request was answered before, as JSON beside the answer it is now getting. */
    private static Map<String, Object> previous(NetworkHistory.Previous previous) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runs", previous.runs());
        out.put("lastAt", previous.lastAt());
        out.put("lastTookMs", previous.lastTookMs());
        out.put("bestTookMs", previous.bestTookMs());
        out.put("lastChars", previous.lastChars());
        out.put("bestChars", previous.bestChars());
        out.put("lastTokens", previous.lastTokens());
        out.put("lastConversation", previous.lastConversation());
        out.put("lastModel", previous.lastModel());
        out.put("lastScore", previous.lastScore());
        out.put("lastSuccess", previous.lastSuccess());
        return out;
    }

    /** One segment list as JSON rows: the phase, the milliseconds and what it produced. */
    private static List<Map<String, Object>> segmentRows(List<Segment> segments) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Segment segment : segments) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", segment.name());
            row.put("ms", segment.ms());
            row.put("chars", segment.chars());
            out.add(row);
        }
        return out;
    }

    /** The milliseconds every phase of a turn took together. */
    private static long segmentTotal(List<Segment> segments) {
        long total = 0;
        for (Segment segment : segments) {
            total += segment.ms();
        }
        return total;
    }

    /** The milliseconds since a nanoTime mark. */
    private static long millis(long mark) {
        return (System.nanoTime() - mark) / 1_000_000L;
    }

    /** The plan as the genetic layer reads it, so the two never share a type. */
    private static List<PersonaEvolution.Step> steps(List<Subtask> plan) {
        List<PersonaEvolution.Step> out = new ArrayList<>();
        for (Subtask task : plan) {
            out.add(new PersonaEvolution.Step(task.id(), task.title(), task.persona(), task.mode(),
                    task.needs()));
        }
        return out;
    }

    /** A genome's division back as the subtasks the runner executes. */
    private static List<Subtask> subtasks(List<PersonaEvolution.Step> steps) {
        List<Subtask> out = new ArrayList<>();
        for (PersonaEvolution.Step step : steps) {
            out.add(new Subtask(step.id(), step.title(), step.persona(), step.mode(), step.needs()));
        }
        return out;
    }

    /** Whether every subtask this one reads has already answered. */
    private static boolean ready(Subtask task, Map<String, String> done) {
        for (String need : task.needs()) {
            if (!done.containsKey(need)) {
                return false;
            }
        }
        return true;
    }

    /** The persona that reads this subtask next, or the coordinator when nothing depends on it. */
    private static String next(List<Subtask> plan, Subtask task) {
        for (Subtask other : plan) {
            if (other.needs().contains(task.id())) {
                return other.persona();
            }
        }
        return "coordinator";
    }

    /** A persona id the plan named, or the first of the shortlist when it named one that is not there. */
    private String known(String id, List<Persona> shortlist) {
        if (id != null && !id.isBlank() && personas.find(id) != null) {
            return id;
        }
        return shortlist.isEmpty() ? "" : shortlist.get(0).id();
    }

    /** The persona behind a subtask, or the nearest one when the plan named none. */
    private Persona personaOf(String id, List<Persona> shortlist) {
        Persona found = id == null || id.isBlank() ? null : personas.find(id);
        if (found != null) {
            return found;
        }
        if (!shortlist.isEmpty()) {
            return shortlist.get(0);
        }
        return personas.defaultPersona();
    }

    /** The persona a turn is reported under: the one named, else the one that opened the plan. */
    private Persona leadPersona(String explicit, List<Subtask> plan, List<Persona> shortlist) {
        if (explicit != null && !explicit.isBlank()) {
            Persona named = personas.find(explicit);
            if (named != null) {
                return named;
            }
        }
        for (Subtask task : plan) {
            Persona found = personas.find(task.persona());
            if (found != null) {
                return found;
            }
        }
        return shortlist.isEmpty() ? personas.defaultPersona() : shortlist.get(0);
    }

    /** The text of the last turn, when that turn is the user's. */
    private static String lastUser(List<Map<String, Object>> messages) {
        if (messages == null || messages.isEmpty()) {
            return null;
        }
        Map<String, Object> last = messages.get(messages.size() - 1);
        Object role = last.get("role");
        if (role != null && !"user".equals(String.valueOf(role))) {
            return null;
        }
        String text = str(last.get("content"));
        return text.isEmpty() ? null : text;
    }

    /** A persona's instructions element, which frames its subtask exactly as that voice was written. */
    private static String instruction(Persona persona) {
        if (persona == null) {
            return "";
        }
        String instructions = persona.instructions();
        if (instructions != null && !instructions.isBlank()) {
            return instructions;
        }
        return persona.systemPrompt() == null ? "" : persona.systemPrompt();
    }

    /** What a persona is for, as the planner reads it: its expertise areas, or its description. */
    private static String areas(Persona persona) {
        List<String> areas = persona.expertiseAreas();
        if (areas == null || areas.isEmpty()) {
            String description = persona.description();
            return clip(description == null || description.isBlank() ? persona.name() : description, 140);
        }
        return clip(String.join(", ", areas), 180);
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
        } catch (Exception error) {
            return null;
        }
    }

    /** A string field of a stored or sent map, never null. */
    public static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** A text cut to a length, with the cut marked so the reader knows there was more. */
    static String clip(String value, int limit) {
        if (value == null) {
            return "";
        }
        String text = value.trim();
        int room = Math.max(1, limit);
        return text.length() <= room ? text : text.substring(0, room).trim() + " ...";
    }

    /** The document path of one conversation's network state. */
    private String path(String conversation) {
        return "/" + STATE_INDEX + "/_doc/" + EsClient.enc(conversation);
    }
}
