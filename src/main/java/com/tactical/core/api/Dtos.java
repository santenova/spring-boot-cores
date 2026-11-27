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
    public record ChatRequest(String prompt, List<Message> messages, String model, String persona) {
    }

    /** One stored turn of a conversation: its role, and the text or content parts it carries. */
    public record ConversationTurn(String role, Object content) {
    }

    /**
     * A conversation body. metadata is the map a client hangs its own keys on, messages are the
     * turns to store, and items is the OpenAI spelling of the same list. persona names the voice
     * outright; without it the last user message is routed to one. model overrides the configured
     * chat model for this turn, and reply=false stores the turns without answering them.
     */
    public record ConversationRequest(Map<String, Object> metadata,
                                      @JsonAlias("items") List<ConversationTurn> messages,
                                      String persona, String model, Boolean reply) {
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

    /** The hits to summarise, with the optional model and how many of them to read. */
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

    /** Where to load the shipped sample documents: the given index, or the default one. */
    public record SampleImportRequest(String index) {
    }

    /** What a sample import did: the index, the counts and one log line per batch. */
    public record SampleImportResult(String index, int total, int indexed, int failed, List<String> log) {
    }

    /**
     * One ingest: the topics, the core they build, and the switches that shape it (query
     * expansion, embeddings, the per-query limit and whether thin matches are dropped).
     */
    public record IngestRequest(List<String> queries, String coreName, Boolean expandQueries, Boolean embed,
                                Integer resultLimit, Boolean skipSingleTag) {
    }

    /** What an ingest did: the index it wrote, its log lines and the indexed, failed and vector counts. */
    public record IngestResult(String index, List<String> log, int indexed, int failed, int vectors) {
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
