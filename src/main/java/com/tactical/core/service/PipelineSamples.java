package com.tactical.core.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The thirty-one pipelines a fresh install starts with, each one a different route through search and
 * the model: cited answers, written briefs, next keywords, tag drill-downs, a landscape report, a
 * full-spectrum run, and more for testing that cover every shape the runner executes, from a
 * single tag count to a four step chain that benchmarks the embedding models before it ingests.
 * Every start adds the ones that are missing. The two benchmark pipelines - embedding-benchmark and
 * ollama-speed-test - are seeded with an hourly schedule already switched on, so the timings are
 * refreshed without anyone defining a schedule first.
 */
public final class PipelineSamples {

    /** The interval the benchmark pipelines run on by default: one hour. */
    private static final long HOURLY_MS = 3_600_000L;

    /** The query a benchmark schedule carries; the benchmark steps themselves ignore it. */
    private static final String BENCH_QUERY = "microplastics in marine food webs and marine conservation";

    /** Holder only: never instantiated. */
    private PipelineSamples() {
    }

    /**
     * The schedule a benchmark sample is seeded with: switched on, once an hour, its first run one
     * interval from now so seeding never fires at once. It lives on the pipeline document itself, so
     * the timer picks it up and GET /api/pipeline reports it with the rest of the definition.
     */
    private static Map<String, Object> hourly() {
        Map<String, Object> schedule = new LinkedHashMap<>();
        schedule.put("enabled", true);
        schedule.put("everyMs", HOURLY_MS);
        schedule.put("query", BENCH_QUERY);
        schedule.put("created", Instant.now().toString());
        schedule.put("nextRun", System.currentTimeMillis() + HOURLY_MS);
        return schedule;
    }

    /** Every sample, in the order the seed writes them. */
    public static List<Map<String, Object>> all() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(citedAnswer());
        out.add(brief());
        out.add(keywords());
        out.add(tagDrilldown());
        out.add(landscape());
        out.add(fullSpectrum());
        out.add(tagsOnly());
        out.add(retrievalOnly());
        out.add(wideCitedAnswer());
        out.add(singleHitBrief());
        out.add(tagScopedAnswer());
        out.add(comparisonTable());
        out.add(evidenceJson());
        out.add(executiveSummary());
        out.add(questionSet());
        out.add(fullAudit());
        out.add(embeddingBenchmark());
        out.add(ollamaSpeedTest());
        out.add(embedThenIngest());
        out.add(rerankedCitedAnswer());
        out.add(rerankedBrief());
        out.add(rerankOnly());
        out.add(deepAudit());
        out.add(enhancedBrief());
        out.add(expertisePanel());
        out.add(tagQuestions());
        out.add(riskRegister());
        out.add(timelineBrief());
        out.add(gapAnalysis());
        out.add(rerankedDigest());
        out.add(nextActions());
        return out;
    }

    /**
     * The benchmark decides which embedding model answers fastest and makes its endpoint the active
     * one, then two cores built from topics on that model.
     */
    private static Map<String, Object> embedThenIngest() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> probe = step("s1", "embedding");
        probe.put("runs", 2);
        probe.put("activate", true);
        steps.add(probe);
        Map<String, Object> marineCore = step("s2", "ingest");
        marineCore.put("queries", List.of("microplastics in marine food webs and marine conservation"));
        marineCore.put("coreName", "microplastics");
        marineCore.put("embed", false);
        steps.add(marineCore);
        Map<String, Object> spaceCore = step("s3", "ingest");
        spaceCore.put("queries", List.of("space craft design"));
        spaceCore.put("coreName", "space craft design");
        spaceCore.put("embed", false);
        steps.add(spaceCore);
        return pipeline("embed-then-ingest", "Fastest embedding, then two cores",
                "The embedding models timed and the fastest endpoint activated, then two cores built "
                        + "from topics.",
                List.of("embeddings", "ingest"), steps);
    }

    /**
     * The seeded Ollama endpoints of the LLM endpoint index pinged on one short prompt, each call
     * timed: the ping times, the model list every host serves and the fastest host, kept with the
     * run in knowledge_pipeline_runs.
     */
    private static Map<String, Object> ollamaSpeedTest() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> ping = step("s1", "speedTest");
        ping.put("runs", 2);
        steps.add(ping);
        Map<String, Object> sample = pipeline("ollama-speed-test", "Ollama speed test",
                "The Ollama endpoints of the LLM endpoint index - ollama, ollama-https, ollama-docker, "
                        + "ollama-host, ollama-ngrok - pinged on one short prompt and scored on that ping "
                        + "against the chat calls they actually answered in the usage log: the ping "
                        + "times, the real call times, the scores, the model list every host serves and "
                        + "the fastest of them, stored with the run.",
                List.of("performance", "models", "ollama"), steps);
        sample.put("schedule", hourly());
        return sample;
    }

    /** The embedding models of every LLM endpoint timed on one probe: which one answers fastest. */
    private static Map<String, Object> embeddingBenchmark() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> probe = step("s1", "embedding");
        probe.put("runs", 2);
        steps.add(probe);
        Map<String, Object> sample = pipeline("embedding-benchmark", "Embedding benchmark",
                "Every embedding model of the LLM endpoint index embedded on one probe, each timed: "
                        + "the fastest model first, with its width in dimensions.",
                List.of("embeddings", "performance", "models"), steps);
        sample.put("schedule", hourly());
        return sample;
    }

    /** One hybrid search, then a cited answer over the originals it found. */
    private static Map<String, Object> citedAnswer() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "hybrid");
        search.put("k", 8);
        steps.add(search);
        Map<String, Object> answer = step("s2", "rag");
        answer.put("limit", 8);
        steps.add(answer);
        return pipeline("hybrid-cited-answer", "Hybrid search, cited answer",
                "One hybrid search, then a cited answer over the originals it found: the shortest useful pipeline.",
                List.of("rag", "hybrid", "citations"), steps);
    }

    /** BM25 over the core, then one completion that writes the brief. */
    private static Map<String, Object> brief() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "text");
        search.put("k", 6);
        steps.add(search);
        Map<String, Object> llm = step("s2", "llm");
        llm.put("prompt", "You are a research analyst. Write a five sentence brief on \"{{query}}\" "
                + "using only the hits below, and name the documents you used.\n\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("bm25-brief", "BM25 brief",
                "A keyword search, then a written brief over the six hits it returned.",
                List.of("brief", "text"), steps);
    }

    /** Semantic search, then the terms a reader should try next as JSON. */
    private static Map<String, Object> keywords() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "knn");
        search.put("k", 10);
        steps.add(search);
        Map<String, Object> llm = step("s2", "llm");
        llm.put("json", true);
        llm.put("prompt", "Read the hits below and answer with a JSON object of one key, keywords: an array "
                + "of five objects, each with a term and a why.\nQUESTION: {{query}}\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("semantic-keywords", "Semantic search, next keywords",
                "A vector search, then the five terms the findings never carried, as JSON.",
                List.of("keywords", "knn"), steps);
    }

    /** The tag path as the query, then a cited answer inside that scope. */
    private static Map<String, Object> tagDrilldown() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "knn");
        search.put("k", 5);
        search.put("tags", List.of("{{query}}"));
        steps.add(search);
        Map<String, Object> answer = step("s2", "rag");
        answer.put("limit", 5);
        steps.add(answer);
        return pipeline("tag-drilldown", "Tag drill-down",
                "The query used as a tag path, then a cited answer from inside that scope.",
                List.of("tags", "rag"), steps);
    }

    /** The tag landscape first, then the hits, then a report that reads both. */
    private static Map<String, Object> landscape() {
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step("s1", "tagCounts"));
        Map<String, Object> search = step("s2", "search");
        search.put("mode", "hybrid");
        search.put("k", 10);
        steps.add(search);
        Map<String, Object> llm = step("s3", "llm");
        llm.put("prompt", "These are the tags in scope:\n{{tags}}\n\nThese are the hits:\n{{hits}}\n\n"
                + "Write a short landscape report on \"{{query}}\": the themes, then the gap the tags leave open.");
        steps.add(llm);
        return pipeline("tag-landscape", "Tag landscape report",
                "Tag counts, then a hybrid search, then a report that reads both: the themes and the gap.",
                List.of("report", "tags", "hybrid"), steps);
    }

    /** Both retrieval modes in a row, and the cited answer over the hybrid list. */
    private static Map<String, Object> fullSpectrum() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> text = step("s1", "search");
        text.put("mode", "text");
        text.put("k", 6);
        steps.add(text);
        Map<String, Object> hybrid = step("s2", "search");
        hybrid.put("mode", "hybrid");
        hybrid.put("k", 6);
        steps.add(hybrid);
        Map<String, Object> answer = step("s3", "rag");
        answer.put("limit", 6);
        steps.add(answer);
        return pipeline("full-spectrum", "Full spectrum, cited answer",
                "BM25, then hybrid, then a cited answer over the hybrid list: both retrievers, one result.",
                List.of("rag", "text", "hybrid"), steps);
    }

    /** Tag counts alone: one step, no search and no model call, so a broken cluster shows at once. */
    private static Map<String, Object> tagsOnly() {
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step("s1", "tagCounts"));
        return pipeline("tags-only", "Tags only",
                "The tag counts of every core in scope: the cheapest smoke test, no search and no model call.",
                List.of("smoke", "tags"), steps);
    }

    /** Both retrievers in a row and nothing else: the two lists side by side, no completion. */
    private static Map<String, Object> retrievalOnly() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> text = step("s1", "search");
        text.put("mode", "text");
        text.put("k", 5);
        steps.add(text);
        Map<String, Object> semantic = step("s2", "search");
        semantic.put("mode", "knn");
        semantic.put("k", 5);
        steps.add(semantic);
        return pipeline("retrieval-only", "Both retrievers, no model",
                "BM25 and kNN side by side without a completion: the cheapest way to compare the two lists.",
                List.of("smoke", "retrieval"), steps);
    }

    /** A wide hybrid net, then a cited answer over the twelve best of it. */
    private static Map<String, Object> wideCitedAnswer() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "hybrid");
        search.put("k", 25);
        steps.add(search);
        Map<String, Object> answer = step("s2", "rag");
        answer.put("limit", 12);
        steps.add(answer);
        return pipeline("wide-cited-answer", "Wide net, cited answer",
                "A 25 hit hybrid search, then a cited answer over the twelve best sources.",
                List.of("rag", "hybrid", "wide"), steps);
    }

    /** One semantic hit, then a brief: the shortest path that still calls the model. */
    private static Map<String, Object> singleHitBrief() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "knn");
        search.put("k", 1);
        steps.add(search);
        Map<String, Object> llm = step("s2", "llm");
        llm.put("prompt", "The single hit below is all you have on \"{{query}}\". Say in three sentences "
                + "what it establishes, and name the one thing it leaves open.\n\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("single-hit-brief", "One hit, three sentences",
                "A one hit semantic search, then a brief on that hit alone: the smallest model call worth making.",
                List.of("brief", "knn", "smoke"), steps);
    }

    /** Tag counts, a tag scoped search, then a cited answer from inside that scope. */
    private static Map<String, Object> tagScopedAnswer() {
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step("s1", "tagCounts"));
        Map<String, Object> search = step("s2", "search");
        search.put("mode", "knn");
        search.put("k", 8);
        search.put("tags", List.of("{{query}}"));
        steps.add(search);
        Map<String, Object> answer = step("s3", "rag");
        answer.put("limit", 8);
        steps.add(answer);
        return pipeline("tag-scoped-answer", "Tag scope, then cited answer",
                "The tag counts first, then a tag scoped semantic search, then a cited answer inside that scope.",
                List.of("tags", "rag", "knn"), steps);
    }

    /** A hybrid search, then a comparison of what the hits say, as JSON. */
    private static Map<String, Object> comparisonTable() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "hybrid");
        search.put("k", 10);
        steps.add(search);
        Map<String, Object> llm = step("s2", "llm");
        llm.put("json", true);
        llm.put("prompt", "Compare what the hits below say about \"{{query}}\" and answer with a JSON object "
                + "of one key, rows: an array of objects with source, position and difference.\n\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("comparison-table", "Comparison table",
                "A hybrid search, then a JSON table of where the sources agree and where they differ.",
                List.of("json", "compare", "hybrid"), steps);
    }

    /** A keyword search, then every claim with the source number it came from, as JSON. */
    private static Map<String, Object> evidenceJson() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "text");
        search.put("k", 12);
        steps.add(search);
        Map<String, Object> llm = step("s2", "llm");
        llm.put("json", true);
        llm.put("prompt", "From the hits below, answer with a JSON object of one key, claims: an array of objects "
                + "with claim, source and confidence. Every claim must name the number of the hit it came from.\n"
                + "QUESTION: {{query}}\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("evidence-json", "Claims with their sources",
                "A twelve hit keyword search, then each claim with the hit number it came from, as JSON.",
                List.of("json", "evidence", "text"), steps);
    }

    /** A hybrid search, then three sentences that end in one action. */
    private static Map<String, Object> executiveSummary() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "hybrid");
        search.put("k", 15);
        steps.add(search);
        Map<String, Object> llm = step("s2", "llm");
        llm.put("prompt", "Write an executive summary of \"{{query}}\" from the hits below: three sentences on "
                + "what is established, then one sentence naming the single next action.\n\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("executive-summary", "Executive summary",
                "A fifteen hit hybrid search, then three sentences of findings and one next action.",
                List.of("summary", "hybrid"), steps);
    }

    /** A semantic search, then the questions the sources can already answer, as JSON. */
    private static Map<String, Object> questionSet() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "knn");
        search.put("k", 10);
        steps.add(search);
        Map<String, Object> llm = step("s2", "llm");
        llm.put("json", true);
        llm.put("prompt", "Read the hits below and answer with a JSON object of one key, questions: an array of five "
                + "objects, each with a question the sources can already answer and the number of the hit that answers it.\n"
                + "TOPIC: {{query}}\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("question-set", "Questions the sources answer",
                "A semantic search, then five questions these sources can already answer, as JSON.",
                List.of("json", "questions", "knn"), steps);
    }

    /** The deepest chain: both retrievers, then hybrid, then a cited answer over the last list. */
    private static Map<String, Object> fullAudit() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> text = step("s1", "search");
        text.put("mode", "text");
        text.put("k", 5);
        steps.add(text);
        Map<String, Object> semantic = step("s2", "search");
        semantic.put("mode", "knn");
        semantic.put("k", 5);
        steps.add(semantic);
        Map<String, Object> hybrid = step("s3", "search");
        hybrid.put("mode", "hybrid");
        hybrid.put("k", 5);
        steps.add(hybrid);
        Map<String, Object> answer = step("s4", "rag");
        answer.put("limit", 5);
        steps.add(answer);
        return pipeline("full-audit", "Full audit, four steps",
                "BM25, kNN, hybrid, then a cited answer: every retriever in one run, for a full audit of a topic.",
                List.of("rag", "audit", "hybrid"), steps);
    }

    /** A wide hybrid net, reordered on the query own terms, then a cited answer over the best eight. */
    private static Map<String, Object> rerankedCitedAnswer() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "hybrid");
        search.put("k", 20);
        steps.add(search);
        Map<String, Object> rerank = step("s2", "rerank");
        rerank.put("top", 8);
        steps.add(rerank);
        Map<String, Object> answer = step("s3", "rag");
        answer.put("limit", 8);
        steps.add(answer);
        return pipeline("reranked-cited-answer", "Reranked hybrid, cited answer",
                "A twenty hit hybrid search, reordered on the query own terms with no model call, then a cited "
                        + "answer over the best eight.",
                List.of("rag", "rerank", "hybrid"), steps);
    }

    /** A wide keyword net, reordered, then a brief over the six that fit the question best. */
    private static Map<String, Object> rerankedBrief() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "text");
        search.put("k", 25);
        steps.add(search);
        Map<String, Object> rerank = step("s2", "rerank");
        rerank.put("top", 6);
        steps.add(rerank);
        Map<String, Object> llm = step("s3", "llm");
        llm.put("prompt", "You are a research analyst. The six hits below were reordered so the ones that match "
                + "\"{{query}}\" come first. Write a five sentence brief from them and name the documents you used."
                + "\n\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("reranked-brief", "Reranked keyword search, brief",
                "A twenty five hit keyword search, reordered on the query own terms, then a brief over the six best.",
                List.of("brief", "rerank", "text"), steps);
    }

    /** The reranker alone: one search and one reorder, no model call at all. */
    private static Map<String, Object> rerankOnly() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "hybrid");
        search.put("k", 30);
        steps.add(search);
        Map<String, Object> rerank = step("s2", "rerank");
        rerank.put("top", 10);
        steps.add(rerank);
        return pipeline("rerank-only", "Rerank only",
                "A thirty hit hybrid search and one lexical reorder: the order the reranker produces, with no model "
                        + "call and no embedding.",
                List.of("smoke", "rerank", "retrieval"), steps);
    }

    /** Every retriever, then the reranker, then a cited answer over the best eight. */
    private static Map<String, Object> deepAudit() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> text = step("s1", "search");
        text.put("mode", "text");
        text.put("k", 20);
        steps.add(text);
        Map<String, Object> semantic = step("s2", "search");
        semantic.put("mode", "knn");
        semantic.put("k", 20);
        steps.add(semantic);
        Map<String, Object> hybrid = step("s3", "search");
        hybrid.put("mode", "hybrid");
        hybrid.put("k", 20);
        steps.add(hybrid);
        Map<String, Object> rerank = step("s4", "rerank");
        rerank.put("top", 8);
        steps.add(rerank);
        Map<String, Object> answer = step("s5", "rag");
        answer.put("limit", 8);
        steps.add(answer);
        return pipeline("deep-audit", "Every retriever, reranked, cited answer",
                "BM25, kNN and hybrid over a wide net, the hybrid list reordered, then a cited answer over the best "
                        + "eight: the deepest chain the runner executes.",
                List.of("rag", "rerank", "audit", "hybrid"), steps);
    }

    /** The task sharpened into a brief, a hybrid search, then the answer to the sharpened task. */
    private static Map<String, Object> enhancedBrief() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> enhance = step("s1", "enhance");
        enhance.put("style", "detailed");
        steps.add(enhance);
        Map<String, Object> search = step("s2", "search");
        search.put("mode", "hybrid");
        search.put("k", 10);
        steps.add(search);
        Map<String, Object> llm = step("s3", "llm");
        llm.put("prompt", "The task was sharpened for you:\n\n{{enhanced}}\n\nAnswer it from the hits below, and "
                + "name the documents you used.\n\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("enhanced-brief", "Sharpened task, brief",
                "The query rewritten into a detailed brief, a hybrid search, then the answer to the sharpened task.",
                List.of("enhance", "brief", "hybrid"), steps);
    }

    /** The task sharpened, the expertise it needs ranked, then a critique in the fitting voice. */
    private static Map<String, Object> expertisePanel() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> enhance = step("s1", "enhance");
        enhance.put("style", "balanced");
        steps.add(enhance);
        Map<String, Object> expertise = step("s2", "expertise");
        expertise.put("top", 5);
        steps.add(expertise);
        Map<String, Object> llm = step("s3", "llm");
        llm.put("persona", "auto");
        llm.put("prompt", "The task, sharpened for you:\n\n{{enhanced}}\n\nThe expertise areas that decide it, "
                + "best first:\n\n{{input}}\n\nWrite a critique: what the task gets right, the three things it "
                + "leaves out, and what to settle before any work starts.");
        steps.add(llm);
        return pipeline("expertise-panel", "Sharpened task, expertise, critique",
                "The query sharpened, the expertise areas it needs ranked across the registry, then a critique "
                        + "written as the top ranked persona.",
                List.of("expertise", "critique", "persona"), steps);
    }

    /** The tags in scope, a search inside one tag path, then the questions it can already answer. */
    private static Map<String, Object> tagQuestions() {
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step("s1", "tagCounts"));
        Map<String, Object> search = step("s2", "search");
        search.put("mode", "knn");
        search.put("k", 8);
        search.put("tags", List.of("{{query}}"));
        steps.add(search);
        Map<String, Object> llm = step("s3", "llm");
        llm.put("json", true);
        llm.put("prompt", "The hits below come from inside the tag \"{{query}}\". Answer with a JSON object of one "
                + "key, questions: an array of five objects, each with a question these sources already answer and "
                + "the number of the hit that answers it.\n\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("tag-questions", "Tag scope, five questions",
                "The tag counts, a semantic search inside that tag path, then five questions the sources inside it "
                        + "can already answer, as JSON.",
                List.of("tags", "json", "knn"), steps);
    }

    /** A hybrid search, then the risks it names with a severity and a mitigation, as JSON. */
    private static Map<String, Object> riskRegister() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "hybrid");
        search.put("k", 15);
        steps.add(search);
        Map<String, Object> llm = step("s2", "llm");
        llm.put("json", true);
        llm.put("prompt", "From the hits below, answer with a JSON object of one key, risks: an array of objects with "
                + "risk, severity (low, medium or high), evidence and mitigation. Only what the hits support.\n"
                + "TOPIC: {{query}}\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("risk-register", "Risk register as JSON",
                "A fifteen hit hybrid search, then every risk it names with a severity, its evidence and a "
                        + "mitigation, as JSON.",
                List.of("json", "risk", "hybrid"), steps);
    }

    /** A hybrid search, then the events it carries as one chronological timeline. */
    private static Map<String, Object> timelineBrief() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "hybrid");
        search.put("k", 12);
        steps.add(search);
        Map<String, Object> llm = step("s2", "llm");
        llm.put("prompt", "Build a chronological timeline of \"{{query}}\" from the hits below: one line per event, "
                + "oldest first, each line naming the document it came from. Where a date is not stated, say so "
                + "instead of guessing.\n\nHITS:\n{{hits}}");
        steps.add(llm);
        return pipeline("timeline-brief", "Chronological timeline",
                "A twelve hit hybrid search, then the events it carries as one timeline, oldest first, each line "
                        + "naming its source.",
                List.of("timeline", "brief", "hybrid"), steps);
    }

    /** The tags in scope, the hits, then the gaps neither of them covers. */
    private static Map<String, Object> gapAnalysis() {
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step("s1", "tagCounts"));
        Map<String, Object> search = step("s2", "search");
        search.put("mode", "hybrid");
        search.put("k", 12);
        steps.add(search);
        Map<String, Object> llm = step("s3", "llm");
        llm.put("prompt", "The tags in scope:\n{{tags}}\n\nThe hits:\n{{hits}}\n\nWrite a gap analysis of "
                + "\"{{query}}\": what the corpus covers well, what it never covers, and the three questions a "
                + "reader would still have to ask somewhere else.");
        steps.add(llm);
        return pipeline("gap-analysis", "Gap analysis",
                "Tag counts, a hybrid search, then what the corpus covers, what it never covers and the questions "
                        + "left open.",
                List.of("gaps", "report", "tags"), steps);
    }

    /** Tags, hits, the reranker, then a digest of the six that fit the question best. */
    private static Map<String, Object> rerankedDigest() {
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step("s1", "tagCounts"));
        Map<String, Object> search = step("s2", "search");
        search.put("mode", "hybrid");
        search.put("k", 20);
        steps.add(search);
        Map<String, Object> rerank = step("s3", "rerank");
        rerank.put("top", 6);
        steps.add(rerank);
        Map<String, Object> llm = step("s4", "llm");
        llm.put("prompt", "The tags in scope:\n{{tags}}\n\nThe six hits that fit \"{{query}}\" best, best "
                + "first:\n{{hits}}\n\nWrite a one page digest: the finding, the evidence behind it, and the tag "
                + "the next search should start from.");
        steps.add(llm);
        return pipeline("reranked-digest", "Tags, reranked hits, digest",
                "Tag counts, a wide hybrid search, the reranker, then a digest of the six hits that fit the "
                        + "question best.",
                List.of("digest", "rerank", "tags"), steps);
    }

    /** A cited answer, then the actions it implies as JSON. */
    private static Map<String, Object> nextActions() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> search = step("s1", "search");
        search.put("mode", "hybrid");
        search.put("k", 8);
        steps.add(search);
        Map<String, Object> answer = step("s2", "rag");
        answer.put("limit", 8);
        steps.add(answer);
        Map<String, Object> llm = step("s3", "llm");
        llm.put("json", true);
        llm.put("prompt", "The answer below was written from the sources on \"{{query}}\". Read it and answer with a "
                + "JSON object of one key, actions: an array of five objects, each with an action, who owns it and "
                + "why it follows from the answer.\n\nANSWER:\n{{input}}");
        steps.add(llm);
        return pipeline("next-actions", "Cited answer, then the actions",
                "A cited answer, then the five actions it implies with an owner and a reason each, as JSON.",
                List.of("json", "actions", "rag"), steps);
    }

    /** One sample document, with the four fields every stored pipeline carries. */
    private static Map<String, Object> pipeline(String id, String name, String description, List<String> tags,
                                                List<Map<String, Object>> steps) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", id);
        doc.put("name", name);
        doc.put("description", description);
        doc.put("tags", tags);
        doc.put("steps", steps);
        return doc;
    }

    /** One step, with its id and type set; the caller adds whatever the type needs. */
    private static Map<String, Object> step(String id, String type) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("id", id);
        step.put("type", type);
        return step;
    }
}
