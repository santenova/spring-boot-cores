package com.tactical.core.api;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

/** Every request and response body the API speaks, in one place. */
public final class Dtos {

    /** Holder only: never instantiated. */
    private Dtos() {
    }

    /** One chat turn: its role (system, user or assistant) and the text it carries. */
    public record Message(String role, String content) {
    }

    /**
     * One chat request. Send either prompt or messages; persona names a registry entry and model
     * overrides the configured chat model for this turn only.
     */
    public record ChatRequest(String prompt, List<Message> messages, String model, String persona,
                              Boolean network) {
    }

    /** One stored turn of a conversation: its role, and the text or content parts it carries. */
    public record ConversationTurn(String role, Object content) {
    }

    /**
     * A conversation body. metadata is the map a client hangs its own keys on, messages are the
     * turns to store, and items is the OpenAI spelling of the same list. persona names the voice
     * outright; without it the last user message is routed to one. model overrides the configured
     * chat model for this turn, reply=false stores the turns without answering them, and network
     * turns the persona network off for this body (it is on by default).
     */
    public record ConversationRequest(Map<String, Object> metadata,
                                      @JsonAlias("items") List<ConversationTurn> messages,
                                      String persona, String model, Boolean reply, Boolean network) {
    }

    /**
     * One search. mode is text, knn or hybrid; k caps the hits, cores narrows the indices and
     * tags turns the call into the tag-scoped kNN search.
     */
    public record SearchRequest(String query, String mode, Integer k, List<String> cores, List<String> tags) {
    }

    /**
     * One hit: where it came from (index and id), how well it scored, the mode that found it,
     * the display fields, its tags, the query that matched and when it was scraped.
     */
    public record SearchHit(String index, String id, double score, String mode, String title, String url,
                            String snippet, List<String> tags, String query, String scrapedAt) {

        /** A copy of this hit carrying a fused score, since a record cannot be mutated. */
        public SearchHit withScore(double newScore) {
            return new SearchHit(index, id, newScore, mode, title, url, snippet, tags, query, scrapedAt);
        }
    }

    /** What a search answers: the hits, the total the cluster reported and what was skipped. */
    public record SearchResult(List<SearchHit> hits, long total, long tookMs, String scopeNote) {
    }

    /** One tag behind the navigation: the tag itself and how many documents carry it. */
    public record TagCount(String tag, long count) {
    }

    /** One core as the UI lists it: its index, label, document count and vector readiness. */
    public record CoreInfo(String index, String label, long documents, boolean hasVectors, Integer dims) {
    }

    /** A synthesis request: the query and the hits a search just returned, plus an optional cap. */
    public record RagRequest(String query, List<SearchHit> hits, Integer limit) {
    }

    /** One source of a cited answer: its number, where it came from and the text that was read. */
    public record RagSource(int n, String title, String url, String text, String from) {
    }

    /** A cited answer, the sources behind it, and a note on how many were read in full. */
    public record RagResult(String answer, List<RagSource> sources, String note) {
    }

    /**
     * The hits to summarise, with the optional model and how many of them to read. hits may be
     * left out: the summary then runs the search for the query itself.
     */
    public record SummaryRequest(String query, List<SearchHit> hits, String model, Integer limit) {
    }

    /** Plain prose over the hits: the themes they share, and the model that wrote them. */
    public record SummaryResult(String summary, String model, int results, long tookMs) {
    }

    /** The hits, the terms already known, and the optional model and cap for the keyword pass. */
    public record KeywordRequest(String query, List<String> known, List<SearchHit> hits, String model,
                                 Integer limit) {
    }

    /** One suggested search term and the reason it is worth trying. */
    public record Keyword(String term, String why) {
    }

    /** The keywords a query has not covered yet, and the model that suggested them. */
    public record KeywordResult(List<Keyword> keywords, String model) {
    }

    /** The hits to turn into questions, with the optional model and how many to ask for. */
    public record QuestionRequest(String query, List<SearchHit> hits, String model, Integer limit) {
    }

    /** One question the hits leave open, and the one thing its answer would settle. */
    public record Question(String question, String why) {
    }

    /** The questions a query's results raise, the model that wrote them and how many hits were read. */
    public record QuestionResult(List<Question> questions, String model, int results, long tookMs) {
    }

    /** The hits to audit for missing evidence, with the optional model and how many gaps to name. */
    public record GapRequest(String query, List<SearchHit> hits, String model, Integer limit) {
    }

    /** One thing the evidence set lacks, why it matters, and the query that would go and find it. */
    public record EvidenceGap(String gap, String why, String nextQuery) {
    }

    /** The evidence gaps of a query's results, the model that found them and how many hits were read. */
    public record GapResult(List<EvidenceGap> gaps, String model, int results, long tookMs) {
    }

    /** The hits to inventory, with how many of them to list. No model is involved. */
    public record InventoryRequest(String query, List<SearchHit> hits, Integer limit) {
    }

    /** How many of the retrieved documents came from one source index. */
    public record InventorySource(String source, int count) {
    }

    /** How many of the retrieved documents carry one tag. */
    public record InventoryTag(String tag, int count) {
    }

    /** One retrieved document: what it is called, where it came from and how much text it holds. */
    public record InventoryRow(String id, String title, String source, List<String> tags, int chars) {
    }

    /** What a query actually retrieved: the total, the sources, the tags and one row per document. */
    public record InventoryResult(String query, int total, List<InventorySource> sources,
                                  List<InventoryTag> tags, List<InventoryRow> entries) {
    }

    /** A queue definition: a name, the prompt in front of every string, and the strings themselves. */
    public record QueueRequest(String name, String prompt, String model, List<String> items) {
    }

    /** One string of a queue with the answer it got, or the reason that call failed. */
    public record QueueItemResult(int n, String item, String answer, boolean ok, String error) {
    }

    /** One run of a queue: what it ran, how many strings answered, and each of their results. */
    public record QueueRunResult(String queue, String run, String model, int items, int ok, int failed,
                                 long tookMs, List<QueueItemResult> results) {
    }

    /** Where to load the shipped sample documents: the given index, or the default one. */
    public record SampleImportRequest(String index) {
    }

    /** What a sample import did: the index, the counts and one log line per batch. */
    public record SampleImportResult(String index, int total, int indexed, int failed, List<String> log) {
    }

    /**
     * One ingest: the topics, the core they build, the switches that shape it (expansion,
     * embeddings, the per-query limit, thin matches, the relevance pass and its threshold) and the
     * source indices to read - every non-core index of the cluster when that list is left out.
     */
    public record IngestRequest(List<String> queries, String coreName, Boolean expandQueries, Boolean embed,
                                Integer resultLimit, Boolean skipSingleTag, Boolean relevanceCheck,
                                Double relevanceThreshold, List<String> sourceIndices) {
    }

    /**
     * What an ingest did: the index it wrote, its log lines, the indexed, failed and vector counts
     * and how many matches the relevance pass filtered out.
     */
    public record IngestResult(String index, List<String> log, int indexed, int failed, int vectors,
                               int filtered) {
    }

    /**
     * One persona as the registry stores it: the slug id, the display fields, the instructions a
     * system message is built from, and the directive itself (systemPrompt). expertiseAreas is
     * the field persona routing is decided by, and it is accepted as expertise_areas too, so an
     * inline persona is defined with the same key an imported export carries.
     */
    public record Persona(String id, String name, String description, String instructions, String tone,
                          String category, String icon, @JsonAlias("expertise_areas") List<String> expertiseAreas,
                          List<String> tags, String systemPrompt, String source) {
    }

    /** What a persona import did: the file read, how many entries it held, created, skipped, and a log. */
    public record PersonaImportResult(String source, int total, int created, int skipped, List<String> log) {
    }

    /** One RAG turn: the query, the retrieval options, the persona and the optional model and cap. */
    public record RagChatRequest(String query, String mode, Integer k, List<String> cores, String persona,
                                 String model, Integer limit) {
    }

    /** One RAG turn answered: the cited answer, the sources read, the hits behind them and the voice. */
    public record RagChatResult(String query, String mode, String answer, List<RagSource> sources,
                                List<SearchHit> hits, String persona, String model, String note,
                                long tookMs) {
    }

    /** One background ingest: its state, the counts it reached and the log lines so far. */
    public record IngestJob(String id, String status, String coreName, List<String> queries, boolean embed,
                            String submittedAt, String startedAt, String finishedAt, int indexed, int failed,
                            int vectors, String error, List<String> log) {
    }

    /** One text transform: the text, which pass to run, and the options that pass needs. */
    public record TextRequest(String text, String mode, String focus, String target, String tone,
                              Integer count, String audience, String format, String keywords,
                              String model) {
    }

    /** The transformed text, any alternatives, the model's notes, the model and the elapsed time. */
    public record TextResult(String mode, String focus, String text, List<String> alternatives,
                             List<String> notes, String model, long timeMs) {
    }

    /** One prompt to sharpen: the rough prompt, a style, and who its answer is for. */
    public record PromptRequest(String prompt, String style, String audience, String model) {
    }

    /** The rewritten prompt, what was added to it, the style, the model and the elapsed time. */
    public record PromptResult(String style, String prompt, List<String> improvements, String model,
                               long timeMs) {
    }

    /** One prompt to route: the prompt itself, and an optional model to decide with. */
    public record RouteRequest(String prompt, String model) {
    }

    /** One runner-up persona: its id, its name and the category it belongs to. */
    public record RouteCandidate(String persona, String name, String why) {
    }

    /** The persona a prompt should be answered by, why, the runners-up, its answer, model and time. */
    public record RouteResult(String prompt, String persona, String name, String reason,
                              List<RouteCandidate> alternatives, String answer, String model,
                              long timeMs) {
    }

    /** One task to solve: the task itself, the style of its enhancement, the area cap and the model. */
    public record SolutionRequest(String task, String style, Integer top, String model) {
    }

    /** One ranked expertise area: its name, the score it was given, the personas that cover it and why. */
    public record SolutionArea(String area, int score, List<String> personas, String why) {
    }

    /**
     * A task solved as one pipeline: the task, its enhancement, the expertise areas ranked against
     * it, the personas behind them, the solution itself and its ten point agenda. The run trace is
     * read to fill those fields and is not part of the answer, so the JSON stays the solution.
     */
    public record SolutionResult(String task, String enhanced, String style,
                                 @JsonProperty("expertise_areas") List<SolutionArea> expertiseAreas,
                                 List<RouteCandidate> personas, String persona, String solution,
                                 List<String> agenda, String model, long tookMs) {
    }
}
