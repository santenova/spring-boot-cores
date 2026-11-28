package com.tactical.core.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The eighteen pipelines a fresh install starts with, each one a different route through search and
 * the model: cited answers, written briefs, next keywords, tag drill-downs, a landscape report, a
 * full-spectrum run, and more for testing that cover every shape the runner executes, from a
 * single tag count to a four step chain that benchmarks the embedding models before it ingests.
 * Every start adds the ones that are missing.
 */
public final class PipelineSamples {

    /** Holder only: never instantiated. */
    private PipelineSamples() {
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
        out.add(embedThenIngest());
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

    /** The embedding models of every LLM endpoint timed on one probe: which one answers fastest. */
    private static Map<String, Object> embeddingBenchmark() {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> probe = step("s1", "embedding");
        probe.put("runs", 2);
        steps.add(probe);
        return pipeline("embedding-benchmark", "Embedding benchmark",
                "Every embedding model of the LLM endpoint index embedded on one probe, each timed: "
                        + "the fastest model first, with its width in dimensions.",
                List.of("embeddings", "performance", "models"), steps);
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
