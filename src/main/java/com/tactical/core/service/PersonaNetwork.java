package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.Persona;
import com.tactical.core.api.Dtos.SearchHit;
import com.tactical.core.api.Dtos.SearchRequest;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger log = LoggerFactory.getLogger(PersonaNetwork.class);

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
     * One custom tool bound to one subtask: the id of a tool in the registry and the args its run
     * fills in. The binding comes from the request itself, or from the planner, and it never reaches
     * a subtask other than the one it names.
     */
    public record ToolUse(String subtask, String tool, Map<String, String> args) {
    }

    /** A drafted plan and the tools the planner attached to its steps, keyed by subtask id. */
    private record Planned(List<Subtask> plan, Map<String, ToolUse> tools) {
    }

    /**
     * One completed turn: the answer, the trace behind it, the bounded context it was built from, the
     * time each phase took and, when the same request was through the network before, how it performed
     * then.
     */
    public record Result(String answer, String conversation, String persona, String personaName, String reason,
                         String summary, String model, int chunks, int contextChars, int budgetChars, long tookMs,
                         List<String> personas, List<Subtask> plan, List<Handoff> handoffs, List<Segment> segments,
                         String promptKey, NetworkHistory.Previous previous,
                         List<Map<String, Object>> projects, List<ToolUse> tools, String endpoint,
                         Map<String, Object> version) {
    }

    private final OllamaClient ollama;
    private final PersonaService personas;
    private final PersonaIndexer index;
    private final TelemetryFeed telemetry;
    private final EsClient es;
    private final ObjectMapper mapper;
    private final PersonaEvolution evolution;
    private final NetworkHistory history;
    private final NetworkLog networkLog;
    private final ProjectManifests projects;
    private final IdeaPipeline ideaPipeline;
    private final ToolRegistry registry;
    private final SearchService search;
    private final LlmEndpoints endpoints;
    private final LlmRouter router;
    private final int budgetChars;
    private final int chunkChars;
    private final int maxPersonas;
    private final int maxSubtasks;
    private final int handoffChars;
    private final int vitalSize;
    private final int documentCount;
    private final int passChars;
    private final int maxPasses;
    private final int complexWords;
    private final List<String> modelPrefs;

    /**
     * Wires the model client, the registry and its index, the telemetry feed and the store, with the
     * bounds the network is held to: tactical.network.budget-chars is the size of one assembled call,
     * chunk-chars the size a request is cut into, max-personas how many voices one plan may use,
     * max-subtasks how many steps it may take and handoff-chars how long one handoff may be. The
     * project manifests are asked for only when the request asks for them, and the tool registry is
     * what a step of the plan may run when the request binds one to it. The endpoint index and the
     * router decide which host the turn runs on.
     */
    public PersonaNetwork(OllamaClient ollama, PersonaService personas, PersonaIndexer index,
                          TelemetryFeed telemetry, EsClient es, ObjectMapper mapper,
                          PersonaEvolution evolution, NetworkHistory history, NetworkLog networkLog,
                          ProjectManifests projects, IdeaPipeline ideaPipeline, ToolRegistry registry,
                          SearchService search, LlmEndpoints endpoints, LlmRouter router,
                          Environment env) {
        this.ollama = ollama;
        this.personas = personas;
        this.index = index;
        this.telemetry = telemetry;
        this.es = es;
        this.mapper = mapper;
        this.evolution = evolution;
        this.history = history;
        this.networkLog = networkLog;
        this.projects = projects;
        this.ideaPipeline = ideaPipeline;
        this.registry = registry;
        this.search = search;
        this.endpoints = endpoints;
        this.router = router;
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
        // the vital list is a hundred personas by default, and it is never shorter than two
        this.vitalSize = Math.max(2, env.getProperty("tactical.network.vital-list", Integer.class, 100));
        // how many stored documents a turn offers its personas to point at instead of repeating
        this.documentCount = Math.max(0,
                env.getProperty("tactical.network.documents", Integer.class, 5));
        // the pass rule: an answer under pass-chars on a step this complex moves once to another
        // voice, and no step is passed more than max-passes times
        this.passChars = Math.max(0, env.getProperty("tactical.network.pass-chars", Integer.class, 240));
        this.maxPasses = Math.max(0, env.getProperty("tactical.network.max-passes", Integer.class, 1));
        this.complexWords = Math.max(1,
                env.getProperty("tactical.network.complex-words", Integer.class, 10));
        // the model a network turn asks for, in the order it prefers them: the first one the host
        // serves is used, so a small model answers when the first choice is not pulled
        this.modelPrefs = parseModels(
                env.getProperty("tactical.network.model", "qwen3:0.6b,llama3:latest"));
    }

    /** A comma separated model list from the configuration, in the order it was written. */
    private static List<String> parseModels(String value) {
        List<String> out = new ArrayList<>();
        if (value == null) {
            return out;
        }
        for (String part : value.split(",")) {
            if (part != null && !part.isBlank()) {
                out.add(part.trim());
            }
        }
        return out;
    }

    /**
     * The host a turn runs on: the id the caller named, or the fastest host the speed test found, so
     * a network turn never runs on a slow host just because it is the active one. The configured
     * active host is the last resort, for an index that holds no ranked host at all.
     */
    private LlmEndpoints.LlmEndpoint host(String requested) {
        String wanted = str(requested);
        if (!wanted.isBlank()) {
            LlmEndpoints.LlmEndpoint named = endpoints.byId(wanted);
            if (named == null) {
                throw new ApiException(404, "No LLM endpoint '" + wanted + "'");
            }
            return named;
        }
        LlmEndpoints.LlmEndpoint fastest = endpoints.byId(router.fastest());
        return fastest == null ? endpoints.active() : fastest;
    }

    /**
     * The chat model a host answers with when the request names none: the first of
     * tactical.network.model the host serves - llama3:latest, then qwen3:0.6b by default - then its
     * configured model while the host serves it, otherwise the first chat model the host lists, since
     * an Ollama installed on this machine carries its own models. A host that cannot be listed keeps
     * the first preferred model, or its configured one when none was named.
     */
    private String servedModel(LlmEndpoints.LlmEndpoint host) {
        String configured = host.chatModel();
        try {
            List<String> served = ollama.listModels(host);
            for (String wanted : modelPrefs) {
                for (String id : served) {
                    if (id != null && id.equalsIgnoreCase(wanted)) {
                        return wanted;
                    }
                }
            }
            for (String id : served) {
                if (id != null && id.equalsIgnoreCase(configured)) {
                    return configured;
                }
            }
            for (String id : served) {
                if (id != null && !id.isBlank() && !id.toLowerCase(Locale.ROOT).contains("embed")) {
                    return id.trim();
                }
            }
        } catch (RuntimeException error) {
            // a host that cannot list its models is asked for the first model the network prefers
        }
        return modelPrefs.isEmpty() ? configured : modelPrefs.get(0);
    }

    /**
     * One model call of a turn: the host the turn chose, then every other host of the index - the
     * ranking's order first - so a host that times out or is unreachable is passed over instead of
     * failing the whole turn. A host that fails is dropped from the ranking until the next speed
     * test, so the calls after it skip it instead of paying the same timeout again, and a fallback
     * host is asked for a model it actually serves.
     */
    private String chat(List<Map<String, String>> messages, LlmEndpoints.LlmEndpoint host,
                        String model, boolean json) {
        RuntimeException last = null;
        boolean first = true;
        for (LlmEndpoints.LlmEndpoint candidate : candidates(host)) {
            String use = first || model == null || model.isBlank() ? model : servedModel(candidate);
            if (use == null || use.isBlank()) {
                use = servedModel(candidate);
            }
            first = false;
            try {
                // its own operation in the usage log, so a network turn reads apart from a chat
                return ollama.network(messages, candidate, use, json);
            } catch (RuntimeException failure) {
                if (!hostFailure(failure)) {
                    throw failure;
                }
                last = failure;
                // dropped until the next test, so the rest of this turn never waits on it again
                router.forget(candidate.id());
                log.warn("Network call moved off {}: {}", candidate.id(), failure.getMessage());
            }
        }
        throw last == null ? new ApiException(502, "No model host answered") : last;
    }

    /**
     * The hosts one call may use: the host the turn chose while the ranking still holds it, then
     * every host the speed test ranked, then the rest of the index. A host that already failed this
     * turn has been dropped from the ranking, so it is not tried first again.
     */
    private List<LlmEndpoints.LlmEndpoint> candidates(LlmEndpoints.LlmEndpoint host) {
        List<String> order = router.ranked();
        List<LlmEndpoints.LlmEndpoint> out = new ArrayList<>();
        if (host != null && (order.isEmpty() || order.contains(host.id()))) {
            out.add(host);
        }
        for (String id : order) {
            LlmEndpoints.LlmEndpoint candidate = endpoints.byId(id);
            if (candidate != null && !out.contains(candidate)) {
                out.add(candidate);
            }
        }
        for (LlmEndpoints.LlmEndpoint candidate : endpoints.all()) {
            if (!out.contains(candidate)) {
                out.add(candidate);
            }
        }
        return out;
    }

    /** Whether a failed call was the host's fault, so another host is worth trying. */
    private static boolean hostFailure(RuntimeException failure) {
        if (!(failure instanceof ApiException api)) {
            return true;
        }
        return api.getStatus() >= 500;
    }

    /**
     * One turn through the network. The thread is what the conversation already holds, so the last
     * user turn is the request; null is returned when that turn is not the user's, exactly as the
     * single-voice chat answers nothing in that case. budget and chunkSize override the configured
     * bounds for this call only, categories and goals frame a request that is answered with project
     * manifests, and tools binds a custom tool to one subtask of the plan. endpoint pins the whole
     * turn to one host of the index; without it the turn runs on the fastest host the speed test
     * found, and every phase of it - the plan, each step, the merge and the summaries - uses that one.
     */
    public Result answer(String conversationId, List<Map<String, Object>> thread, String explicit,
                         String model, Integer budget, Integer chunkSize, List<String> categories,
                         List<String> goals, List<ToolUse> tools, String endpoint) {
        long started = System.currentTimeMillis();
        String prompt = lastUser(thread);
        if (prompt == null) {
            return null;
        }
        String conversation = conversationId == null || conversationId.isBlank()
                ? "net_" + UUID.randomUUID().toString().replace("-", "") : conversationId;
        // the whole turn runs on one host: the one the caller named, or the fastest of the index
        LlmEndpoints.LlmEndpoint host = host(endpoint);
        String chosenModel = model == null || model.isBlank() ? servedModel(host) : model;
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
        // the trail opens here: the request as it arrived, and every batch it was cut into
        String turnId = networkLog.begin();
        networkLog.write(turnId, conversation, "request", "", prompt,
                Map.of("chunks", chunks.size(), "budgetChars", room, "promptKey", promptKey));
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            networkLog.write(turnId, conversation, "chunk", "", chunks.get(i),
                    Map.of("n", i + 1, "of", chunks.size()));
            parts.add(chunks.size() == 1 ? chunks.get(i)
                    : summarise(chunks.get(i), host, chosenModel,
                            "section " + (i + 1) + " of " + chunks.size()));
        }
        String request = String.join("\n\n", parts);
        networkLog.write(turnId, conversation, "assembled", "", request,
                Map.of("chunks", chunks.size(), "summaryChars", summary.length()));
        segments.add(new Segment("chunking", millis(mark), request.length()));

        // 1b. the documents a step may point at instead of repeating them. A persona answers short
        //     and cites the stored document by its index and id, which is what keeps the answer
        //     small; the coordinator reads the cited documents itself before it merges.
        mark = System.nanoTime();
        List<SearchHit> documents = documents(request);
        networkLog.write(turnId, conversation, "documents", "", documentsText(documents),
                Map.of("count", documents.size()));
        segments.add(new Segment("documents", millis(mark), documents.size()));

        // 2. the required personas, then the plan they are chosen from
        mark = System.nanoTime();
        List<Persona> shortlist = shortlist(prompt, explicit);
        // the vital list may hold a hundred personas; the planner reads a bounded slice of it, so a
        // large registry never turns the plan call into a wall of persona ids
        List<Persona> voices = shortlist.size() > maxPersonas * 2
                ? new ArrayList<>(shortlist.subList(0, maxPersonas * 2)) : shortlist;
        segments.add(new Segment("selection", millis(mark), shortlist.size()));

        mark = System.nanoTime();
        Planned drafted = plan(request, summary, voices, host, chosenModel);
        List<Subtask> plan = drafted.plan();
        segments.add(new Segment("plan", millis(mark), plan.size()));

        // 2b. the genetic layer: it evolves the vital personas, the moderator and the division over the
        //     turns that share a persona pool, and hands back the genome this turn runs. With it off,
        //     the drafted plan runs as it is and nothing below changes.
        mark = System.nanoTime();
        PersonaEvolution.Outcome evolved = evolution.next(conversation, steps(plan), voices, room);
        PersonaEvolution.Genome genome = evolved == null ? null : evolved.genome();
        if (genome != null && !genome.steps().isEmpty()) {
            plan = subtasks(genome.steps());
        }
        Persona moderator = genome == null ? null : personaOf(genome.moderator(), shortlist);
        segments.add(new Segment("evolution", millis(mark), plan.size()));

        // 2c. the tools this turn runs: the ones the request bound to a step by id, title or persona,
        //     over the ones the planner chose from the registry. Each runs for its own subtask only.
        Map<String, ToolUse> assigned = assign(plan, tools, drafted.tools());

        // the plan as it runs, with the vital list and the moderator behind it
        List<String> vital = new ArrayList<>();
        for (Persona persona : shortlist) {
            vital.add(persona.id());
        }
        networkLog.write(turnId, conversation, "plan", "", planText(plan),
                Map.of("vital", vital, "moderator", moderator == null ? "" : moderator.id(),
                        "model", chosenModel, "subtasks", plan.size(), "tools", toolText(assigned)));

        // 3. the waves: everything whose needs are met runs together, in parallel or in sequence
        Map<String, Handoff> handoffs = new LinkedHashMap<>();
        Map<String, String> done = new LinkedHashMap<>();
        Set<String> used = new LinkedHashSet<>();
        // the documents each step pointed at, so the coordinator reads them once instead of the
        // persona repeating what they say
        Map<String, List<String>> cited = new LinkedHashMap<>();
        // the steps that already moved to another voice, so a step is never passed twice
        Set<String> passed = new LinkedHashSet<>();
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
                List<Map<String, String>> messages =
                        context(task, voices, summary, request, thread, prompt, handoffs, room, documents);
                ToolUse use = assigned.get(task.id());
                if (use != null) {
                    // the tool runs for this subtask only, and what it answered is handed to it
                    String evidence = useTool(turnId, conversation, task, use);
                    if (!evidence.isBlank()) {
                        messages.add(Map.of("role", "system", "content", evidence));
                    }
                }
                contexts.add(messages);
            }
            boolean parallel = wave.size() > 1
                    && wave.stream().anyMatch(task -> "parallel".equals(task.mode()));
            List<Timed> answers = run(contexts, host, chosenModel, parallel);
            for (int i = 0; i < wave.size(); i++) {
                Subtask task = wave.get(i);
                // the step keeps its id while the voice behind it may change, so the queue is drained
                // by the id and not by the record a pass would have replaced
                String taskId = task.id();
                Timed timed = answers.get(i);
                String produced = timed.answer();
                // the answer keeps its references apart from its text: the refs go into the trail
                // and the coordinator, never into the words the user reads
                Parsed split = parsed(produced);
                produced = split.text();
                if (!split.refs().isEmpty()) {
                    cited.put(taskId, split.refs());
                }
                // 3a. the pass rule: a step the persona handed to another voice, or one that came back
                //     too thin for a step this complex, is answered once more before it hands off
                Pass pass = pass(task, split, voices, passed);
                if (pass != null) {
                    List<Map<String, String>> again = new ArrayList<>(contexts.get(i));
                    again.add(Map.of("role", "system", "content",
                            "This step was passed to you by " + task.persona() + " because "
                                    + pass.why() + ". Their answer was:\n" + clip(produced, 1200)
                                    + "\nAnswer the step yourself, with what they left out."));
                    long passMark = System.nanoTime();
                    Timed retried = run(List.of(again), host, chosenModel, false).get(0);
                    segments.add(new Segment("pass " + pass.from() + " to " + pass.to(),
                            millis(passMark), retried.answer().length()));
                    split = parsed(retried.answer());
                    produced = split.text();
                    if (!split.refs().isEmpty()) {
                        cited.put(taskId, split.refs());
                    }
                    task = new Subtask(taskId, task.title(), pass.to(), task.mode(), task.needs());
                    passed.add(taskId);
                    networkLog.write(turnId, conversation, "pass", pass.from(),
                            clip(pass.why(), 500), Map.of("subtask", taskId, "to", pass.to(),
                                    "asked", pass.asked()));
                }
                producedChars += produced.length();
                producedMessages++;
                segments.add(new Segment("persona " + task.persona(), timed.ms(), produced.length()));
                pending.removeIf(other -> other.id().equals(taskId));
                done.put(taskId, produced);
                used.add(task.persona());
                // what this persona was asked, and what it answered
                Map<String, Object> event = new LinkedHashMap<>();
                event.put("subtask", task.title());
                event.put("next", next(plan, task));
                event.put("answer", clip(produced, 4000));
                event.put("answerChars", produced.length());
                event.put("refs", split.refs());
                event.put("ms", timed.ms());
                networkLog.write(turnId, conversation, "persona", task.persona(),
                        promptText(contexts.get(i)), event);
                Handoff handoff = new Handoff(task.persona(), next(plan, task), task.title(),
                        clip(produced, handoffChars), produced.length(), 0L);
                handoffs.put(task.id(), handoff);
                publish(conversation, "handoff", handoff);
            }
        }

        // 4. the coordinator merges the handoffs, then the turn is folded into the running summary
        mark = System.nanoTime();
        // the documents the steps cited are read once here, so no persona had to repeat them
        String evidence = references(cited);
        String answer = synthesise(request, summary, handoffs, evidence, host, chosenModel, room, moderator);
        networkLog.write(turnId, conversation, "synthesis", moderator == null ? "" : moderator.id(), answer,
                Map.of("handoffs", handoffs.size(), "chars", answer.length(),
                        "refs", cited.values().stream().flatMap(List::stream).distinct().toList()));
        segments.add(new Segment("synthesis", millis(mark), answer.length()));

        // 4b. a request for win-win projects is answered with the manifests themselves: as many
        //     projects and actions as the request names, each project with what has to be in place,
        //     the first moves and its actions, filed in knowledge_projects and in the network log
        //     under this turn. The answer becomes the overall summary over them.
        List<Map<String, Object>> manifests = new ArrayList<>();
        ProjectManifests.Plan wanted = projects.wanted(prompt, categories, goals);
        if (wanted.projects() > 0) {
            mark = System.nanoTime();
            String voice = moderator != null ? moderator.id()
                    : used.stream().findFirst().orElse("");
            try {
                manifests = projects.build(turnId, conversation, prompt, voice, chosenModel, wanted);
            } catch (RuntimeException error) {
                log.warn("The projects of this turn could not be built: {}", error.getMessage());
            }
            if (!manifests.isEmpty()) {
                answer = projects.overall(manifests, chosenModel);
                networkLog.write(turnId, conversation, "projects", voice, answer,
                        Map.of("count", manifests.size(), "ids", ids(manifests)));
            }
            segments.add(new Segment("projects", millis(mark), manifests.size()));
        }

        // the version this turn's ideas belong to: a turn that produced manifests opens a new run
        // version of the prompt and files them in the shared index with it, while a turn that
        // produced none reports the version its prompt already has, so every answer is versioned
        Map<String, Object> version = manifests.isEmpty()
                ? ideaPipeline.version(prompt)
                : ideaPipeline.recordTurn(prompt, conversation, turnId, manifests, chosenModel);

        mark = System.nanoTime();
        String folded = summarise(summary.isBlank()
                        ? prompt + "\n\n" + answer
                        : summary + "\n\nUser: " + prompt + "\n\nNetwork: " + answer,
                host, chosenModel, "the running summary of the conversation");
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
                new ArrayList<>(handoffs.values()), segments, promptKey, previous, manifests,
                new ArrayList<>(assigned.values()), host.id(), version);
        // the turn closes with the answer the caller got, and where the time went
        Map<String, Object> closing = new LinkedHashMap<>();
        closing.put("tookMs", tookMs);
        closing.put("tokens", producedTokens);
        closing.put("messages", producedMessages);
        closing.put("personas", result.personas());
        closing.put("segments", segmentRows(segments));
        networkLog.write(turnId, conversation, "response", result.persona() == null ? "" : result.persona(),
                answer, closing);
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
        turn.put("projects", manifests.size());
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
        out.put("projects", result.projects() == null ? List.of() : result.projects());
        out.put("projectCount", result.projects() == null ? 0 : result.projects().size());
        // the version of the ideas this turn belongs to, so two refinements of one prompt are told apart
        Map<String, Object> version = result.version() == null
                ? new LinkedHashMap<>() : result.version();
        out.put("prompt_fingerprint", version.getOrDefault("prompt_fingerprint", ""));
        out.put("run_version", version.getOrDefault("run_version", 0));
        out.put("evolution_generation", version.getOrDefault("evolution_generation", 0));
        out.put("tools", toolRows(result.tools()));
        out.put("persona", result.persona());
        out.put("persona_name", result.personaName());
        out.put("reason", result.reason());
        out.put("model", result.model());
        out.put("endpoint", result.endpoint());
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

    /**
     * The vital list: the one persona named outright, then the nearest the index holds, up to
     * tactical.network.vital-list entries - a hundred by default. The list is built per request from
     * the persona index, so it follows the request and the size of the registry instead of a fixed
     * slice: a request with nothing close by gets the few personas the index does hold, and a full
     * registry fills the list. It is never shorter than two, and never longer than the registry.
     */
    private List<Persona> shortlist(String prompt, String explicit) {
        List<Persona> out = new ArrayList<>();
        if (explicit != null && !explicit.isBlank()) {
            out.add(personas.require(explicit));
        }
        for (PersonaIndexer.Match match : index.nearest(prompt, Math.max(2, vitalSize))) {
            Persona found = personas.find(match.id());
            if (found != null && out.size() < vitalSize
                    && out.stream().noneMatch(known -> known.id().equals(found.id()))) {
                out.add(found);
            }
        }
        if (out.isEmpty()) {
            Persona fallback = personas.defaultPersona();
            if (fallback != null) {
                out.add(fallback);
            }
        }
        return out;
    }

    /**
     * The plan: one JSON-mode call over the request, the running summary, the personas available and
     * the tools a step may run. A model that answers prose instead of JSON still produces a plan - one
     * subtask in the nearest persona - so a turn is never lost to an unreadable answer.
     */
    private Planned plan(String request, String summary, List<Persona> shortlist,
                         LlmEndpoints.LlmEndpoint host, String model) {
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
        List<ToolRegistry.Tool> available = registry.list();
        if (!available.isEmpty()) {
            user.append("\nA step that needs live data may run one of these tools; most steps need none:\n");
            for (ToolRegistry.Tool tool : available) {
                user.append("- ").append(tool.id()).append(": ").append(tool.description()).append('\n');
            }
            user.append("A step that runs one names it in tool, with the args its run fills in.\n");
        }
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content",
                "You are the coordinator of a network of personas. You split a request into the "
                        + "smallest set of subtasks that answers it, and you never invent a persona."));
        messages.add(Map.of("role", "user", "content", user.toString()));

        JsonNode parsed = readJson(chat(messages, host, model, true));
        List<Subtask> out = new ArrayList<>();
        Map<String, ToolUse> tools = new LinkedHashMap<>();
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
                String subtaskId = id.isEmpty() ? "t" + position : id;
                out.add(new Subtask(subtaskId, clip(title, 200),
                        known(row.path("persona").asText("").trim(), shortlist),
                        row.path("mode").asText("sequence").trim(), needs));
                JsonNode tool = row.path("tool");
                String toolId = tool.path("id").asText("").trim();
                if (!toolId.isEmpty()) {
                    // the planner chose a tool for this step: it runs for this subtask only
                    Map<String, String> args = new LinkedHashMap<>();
                    tool.path("args").fields().forEachRemaining(entry ->
                            args.put(entry.getKey(), entry.getValue().asText("")));
                    tools.put(subtaskId, new ToolUse(subtaskId, toolId, args));
                }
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
        return new Planned(out, tools);
    }

    /** One subtask as the model reads it: its voice, the summary, the retrieved turns and the handoffs. */
    private List<Map<String, String>> context(Subtask task, List<Persona> shortlist, String summary,
                                              String request, List<Map<String, Object>> thread, String prompt,
                                              Map<String, Handoff> handoffs, int room,
                                              List<SearchHit> documents) {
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
        if (documents != null && !documents.isEmpty()) {
            user.append("\n\nStored documents you may point at instead of repeating them:\n");
            for (SearchHit hit : documents) {
                user.append("- ").append(hit.index()).append('/').append(hit.id()).append(": ")
                        .append(clip(hit.title(), 120));
                if (hit.snippet() != null && !hit.snippet().isBlank()) {
                    user.append(" - ").append(clip(hit.snippet(), 200));
                }
                user.append('\n');
            }
            user.append("Do not restate what a document says. End your answer with one line: "
                    + "REFS: the documents you used, as index/id, comma separated, or REFS: none.");
        }
        user.append("\nPass the step on when it needs an expertise you do not have, when it needs "
                + "evidence you were not given, or when it is really several steps: end with one line "
                + "PASS: the id of the persona who should take it and why. Otherwise answer it yourself.");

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
                              String evidence, LlmEndpoints.LlmEndpoint host, String model, int room,
                              Persona moderator) {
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
        if (evidence != null && !evidence.isBlank()) {
            user.append("The documents the steps cited, so you never have to repeat them:\n")
                    .append(clip(evidence, room / 3)).append('\n');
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
        return chat(messages, host, model, false).trim();
    }

    /** One compression call: the text, or the running summary, folded into something short. */
    private String summarise(String text, LlmEndpoints.LlmEndpoint host, String model, String label) {
        if (text == null || text.isBlank()) {
            return "";
        }
        List<Map<String, String>> messages = List.of(
                Map.of("role", "system", "content",
                        "You compress text for a bounded context window. Keep names, numbers, "
                                + "decisions and open questions. No preamble, no heading."),
                Map.of("role", "user", "content", "Summarise " + label + " in at most "
                        + Math.max(120, handoffChars) + " characters:\n\n" + clip(text, chunkChars * 2)));
        return chat(messages, host, model, false).trim();
    }

    /** The contexts of one wave, answered together when the plan says parallel and in order otherwise. */
    private List<Timed> run(List<List<Map<String, String>>> contexts, LlmEndpoints.LlmEndpoint host,
                            String model, boolean parallel) {
        List<Timed> answers = new ArrayList<>();
        if (!parallel) {
            for (List<Map<String, String>> messages : contexts) {
                long mark = System.nanoTime();
                String answer = chat(messages, host, model, false);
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
                    String answer = chat(messages, host, model, false);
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
    /** The plan as plain text, one line per subtask, for the log. */
    private static String planText(List<Subtask> plan) {
        StringBuilder out = new StringBuilder();
        for (Subtask task : plan) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(task.id()).append(" [").append(task.persona()).append("] ").append(task.title());
            if (!task.needs().isEmpty()) {
                out.append(" (needs ").append(String.join(", ", task.needs())).append(')');
            }
        }
        return out.toString();
    }

    /** One persona's prompt as plain text, so the log holds what it was actually asked. */
    private static String promptText(List<Map<String, String>> messages) {
        StringBuilder out = new StringBuilder();
        for (Map<String, String> message : messages) {
            if (out.length() > 0) {
                out.append("\n\n");
            }
            out.append(message.getOrDefault("role", "user")).append(": ")
                    .append(message.getOrDefault("content", ""));
        }
        return out.toString();
    }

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

    /**
     * The tools of a turn: the ones the request bound to a step by subtask id, title or persona, over
     * the ones the planner chose. A binding replaces what the planner chose for that step, so an
     * explicit tool is always the one that runs.
     */
    private static Map<String, ToolUse> assign(List<Subtask> plan, List<ToolUse> explicit,
                                               Map<String, ToolUse> planned) {
        Map<String, ToolUse> out = new LinkedHashMap<>(planned == null ? Map.of() : planned);
        if (explicit == null) {
            return out;
        }
        for (ToolUse use : explicit) {
            if (use == null || use.tool() == null || use.tool().isBlank()) {
                continue;
            }
            for (Subtask task : plan) {
                if (matches(use.subtask(), task)) {
                    out.put(task.id(), new ToolUse(task.id(), use.tool().trim(),
                            use.args() == null ? Map.of() : use.args()));
                    break;
                }
            }
        }
        return out;
    }

    /** Whether a binding names this step: by its id, its persona, or a word of its title. */
    private static boolean matches(String selector, Subtask task) {
        String key = selector == null ? "" : selector.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) {
            return false;
        }
        return key.equals(task.id().toLowerCase(Locale.ROOT))
                || key.equals(task.persona().toLowerCase(Locale.ROOT))
                || task.title().toLowerCase(Locale.ROOT).contains(key);
    }

    /**
     * One tool run for one subtask: the registry makes the call, the answer is written into the turn's
     * trail with its args, its status and its output, and the text comes back for the persona that
     * answers the step. A tool that fails leaves a line in the trail and the step answers without it,
     * so a dead tool never fails the turn.
     */
    private String useTool(String turnId, String conversation, Subtask task, ToolUse use) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("subtask", task.id());
        event.put("subtaskTitle", task.title());
        event.put("persona", task.persona());
        event.put("tool", use.tool());
        event.put("args", use.args());
        try {
            Map<String, Object> result = registry.run(use.tool(), use.args(), Map.of());
            String body = str(result.get("body"));
            event.put("status", result.get("status"));
            event.put("ok", result.get("ok"));
            event.put("ms", result.get("ms"));
            networkLog.write(turnId, conversation, "tool", task.persona(), clip(body, 4000), event);
            return "The tool " + use.tool() + " answered this step (" + result.get("status") + "):\n"
                    + clip(body, 2000) + "\nUse what it returned where it belongs in your answer.";
        } catch (RuntimeException error) {
            event.put("ok", false);
            event.put("error", error.getMessage());
            networkLog.write(turnId, conversation, "tool", task.persona(),
                    clip(String.valueOf(error.getMessage()), 500), event);
            log.warn("The tool {} of subtask {} could not run: {}", use.tool(), task.id(),
                    error.getMessage());
            return "";
        }
    }

    /** The tools of a turn as one line each, for the plan entry of the trail. */
    private static List<String> toolText(Map<String, ToolUse> tools) {
        List<String> out = new ArrayList<>();
        for (ToolUse use : tools.values()) {
            out.add(use.subtask() + "=" + use.tool());
        }
        return out;
    }

    /** The tools of a turn as JSON rows: which step, which tool and the args it ran with. */
    private static List<Map<String, Object>> toolRows(List<ToolUse> tools) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (tools == null) {
            return out;
        }
        for (ToolUse use : tools) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("subtask", use.subtask());
            row.put("tool", use.tool());
            row.put("args", use.args());
            out.add(row);
        }
        return out;
    }

    /** A list of strings from a request field: an array, or one comma separated string. */
    public static List<String> lists(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
            return out;
        }
        String text = str(value);
        if (!text.isBlank()) {
            for (String part : text.split("[,;]")) {
                if (!part.isBlank()) {
                    out.add(part.trim());
                }
            }
        }
        return out;
    }

    /**
     * The tools a request binds to its subtasks: one row per binding with the step it names, the tool
     * and the args its run fills in. A row that names no step is ignored, so a malformed binding can
     * never run a tool the turn did not attach it to.
     */
    public static List<ToolUse> toolUses(Object value) {
        List<ToolUse> out = new ArrayList<>();
        if (!(value instanceof List<?> list)) {
            return out;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String tool = str(row.get("tool"));
            if (tool.isBlank()) {
                continue;
            }
            String subtask = str(row.get("subtask"));
            if (subtask.isBlank()) {
                subtask = str(row.get("step"));
            }
            if (subtask.isBlank()) {
                continue;
            }
            Map<String, String> args = new LinkedHashMap<>();
            if (row.get("args") instanceof Map<?, ?> given) {
                for (Map.Entry<?, ?> entry : given.entrySet()) {
                    if (entry.getKey() != null) {
                        args.put(String.valueOf(entry.getKey()), str(entry.getValue()));
                    }
                }
            }
            out.add(new ToolUse(subtask, tool, args));
        }
        return out;
    }

    /**
     * One persona answer split from the lines it ends with: the words it wrote, the documents it used
     * in its REFS line, and the voice it passed the step to in its PASS line, with the reason.
     */
    private record Parsed(String text, List<String> refs, String pass, String why) {
    }

    /**
     * A persona answer as the turn reads it: the words it wrote, the documents it ended with in its
     * REFS line and the voice it passed the step to in its PASS line. A model that writes neither line
     * answers exactly as it did before, so nothing depends on a reference or a pass being present.
     */
    private static Parsed parsed(String answer) {
        List<String> refs = new ArrayList<>();
        String pass = "";
        String why = "";
        StringBuilder text = new StringBuilder();
        for (String line : String.valueOf(answer).split("\\n")) {
            String marker = line.trim().toUpperCase(Locale.ROOT);
            if (marker.startsWith("REFS:")) {
                for (String part : line.substring(line.indexOf(':') + 1).split("[,;]")) {
                    String ref = part.trim();
                    if (!ref.isEmpty() && !"none".equalsIgnoreCase(ref) && !refs.contains(ref)) {
                        refs.add(ref);
                    }
                }
                continue;
            }
            if (marker.startsWith("PASS:")) {
                String body = line.trim().substring(5).trim();
                int dash = body.indexOf(" - ");
                int colon = body.indexOf(':');
                if (dash > 0) {
                    why = body.substring(dash + 3).trim();
                    body = body.substring(0, dash).trim();
                } else if (colon > 0) {
                    why = body.substring(colon + 1).trim();
                    body = body.substring(0, colon).trim();
                }
                pass = body.trim();
                continue;
            }
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(line);
        }
        return new Parsed(text.toString().trim(), refs, pass, why);
    }

    /**
     * The documents a turn offers its personas: the nearest the cores hold for the request, carried as
     * their index, id, title and a short snippet. A search that finds nothing, or a cluster that does
     * not answer, leaves the turn without documents rather than failing it.
     */
    private List<SearchHit> documents(String request) {
        if (documentCount <= 0 || request == null || request.isBlank()) {
            return List.of();
        }
        try {
            return search.search(new SearchRequest(request, "hybrid", documentCount, null, null)).hits();
        } catch (RuntimeException error) {
            log.debug("No documents for this turn: {}", error.getMessage());
            return List.of();
        }
    }

    /** The documents of a turn as one line each, for the trail. */
    private static String documentsText(List<SearchHit> documents) {
        StringBuilder out = new StringBuilder();
        for (SearchHit hit : documents) {
            out.append("- ").append(hit.index()).append('/').append(hit.id()).append(": ")
                    .append(clip(hit.title(), 120)).append('\n');
        }
        return out.toString();
    }

    /**
     * What the cited documents say, read once from the cluster: the text of each document a step
     * pointed at, clipped, so the coordinator answers from the source instead of a persona repeating
     * it. At most eight documents are read, and one that is gone is skipped.
     */
    private String references(Map<String, List<String>> cited) {
        Set<String> wanted = new LinkedHashSet<>();
        for (List<String> refs : cited.values()) {
            wanted.addAll(refs);
        }
        StringBuilder out = new StringBuilder();
        int read = 0;
        for (String token : wanted) {
            if (read >= 8 || out.length() > 4000) {
                break;
            }
            int slash = token.indexOf('/');
            if (slash <= 0 || slash == token.length() - 1) {
                continue;
            }
            String index = token.substring(0, slash);
            String id = token.substring(slash + 1);
            EsClient.EsResponse response = es.raw("GET", "/" + index + "/_doc/" + EsClient.enc(id), null);
            if (!response.ok()) {
                continue;
            }
            JsonNode source = response.body().has("_source")
                    ? response.body().path("_source") : response.body();
            String text = source.path("text").asText("");
            if (text.isBlank()) {
                text = source.path("content").asText("");
            }
            if (text.isBlank()) {
                text = source.path("snippet").asText(source.path("title").asText(""));
            }
            if (text.isBlank()) {
                continue;
            }
            out.append("- ").append(token).append(": ").append(clip(text, 600)).append('\n');
            read++;
        }
        return out.toString();
    }

    /** One pass of a step to another voice: who answered, who takes it, why, and whether the step asked. */
    private record Pass(String from, String to, String why, boolean asked) {
    }

    /**
     * The pass rule. A step moves to another voice when the persona answering it names one in its PASS
     * line, or when the step is complex - a long title or two dependencies - and the answer came back
     * under tactical.network.pass-chars. A step passes at most tactical.network.max-passes times, never
     * to the voice that just answered, and only to a persona the vital list already holds.
     */
    private Pass pass(Subtask task, Parsed answer, List<Persona> voices, Set<String> passed) {
        if (passed.contains(task.id()) || maxPasses <= 0 || voices.isEmpty()) {
            return null;
        }
        String named = answer.pass() == null ? "" : answer.pass().trim();
        if (!named.isEmpty()) {
            // only a voice the vital list already holds can take the step: an id or a name it knows
            Persona to = null;
            for (Persona candidate : voices) {
                if (candidate.id().equalsIgnoreCase(named) || candidate.name().equalsIgnoreCase(named)) {
                    to = candidate;
                    break;
                }
            }
            if (to != null && !to.id().equals(task.persona())) {
                return new Pass(task.persona(), to.id(),
                        answer.why().isBlank() ? "it needs another expertise" : answer.why(), true);
            }
        }
        if (!complex(task) || answer.text().length() >= passChars) {
            return null;
        }
        // nothing was asked for: a thin answer on a complex step goes to the next voice of the list
        int current = 0;
        for (int i = 0; i < voices.size(); i++) {
            if (voices.get(i).id().equals(task.persona())) {
                current = i;
                break;
            }
        }
        Persona next = voices.get((current + 1) % voices.size());
        if (next.id().equals(task.persona())) {
            return null;
        }
        return new Pass(task.persona(), next.id(), "the answer came back at "
                + answer.text().length() + " characters for a step this complex", false);
    }

    /** Whether a step is complex: a long title, or one that reads two other steps. */
    private boolean complex(Subtask task) {
        int words = task.title().isBlank() ? 0 : task.title().trim().split("\\s+").length;
        return words >= complexWords || task.needs().size() >= 2;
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

    /** The ids of the projects of a turn, so the log event names them. */
    private static List<String> ids(List<Map<String, Object>> projects) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> project : projects) {
            out.add(str(project.get("id")));
        }
        return out;
    }

    /** The document path of one conversation's network state. */
    private String path(String conversation) {
        return "/" + STATE_INDEX + "/_doc/" + EsClient.enc(conversation);
    }
}
