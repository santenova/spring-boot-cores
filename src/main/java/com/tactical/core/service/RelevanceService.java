package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Scores the matches of one topic for how strongly they are about it. A topic is expanded into
 * many terms and every term is searched on its own, so the combined matches carry plenty of
 * documents that merely contain one of the words; this pass reads each one against the topic the
 * caller actually asked for, and the caller drops what falls below the threshold.
 */
@Service
public class RelevanceService {

    /** What a score has to reach to be kept: 0.5 keeps what is clearly about the topic. */
    public static final double DEFAULT_THRESHOLD = 0.5;

    /** One model call scores this many documents, few enough that each is read on its merits. */
    private static final int BATCH = 10;

    /** What the model is told before the documents: judge the title and the snippet, nothing else. */
    private static final String SYSTEM = "You decide whether a search result belongs in the result "
            + "set for a topic. A document that merely contains a word of the topic is not enough: it "
            + "has to be about the topic. Judge only what the title and the snippet say. Never invent "
            + "content. Answer with JSON only.";

    private final OllamaClient ollama;
    private final ObjectMapper mapper;

    /** Wires the host that answers and the mapper the answer is read with. */
    public RelevanceService(OllamaClient ollama, ObjectMapper mapper) {
        this.ollama = ollama;
        this.mapper = mapper;
    }

    /** One document as the pass sees it: its address, its title and its snippet. */
    public record Item(String key, String title, String snippet) {
    }

    /** The score of every document the model answered for, and the count it did not score. */
    public record Scored(Map<String, Double> scores, int failures) {
    }

    /**
     * Scores every document from 0 to 1 for how strongly it is about the topic. A batch the model
     * could not answer is counted as unscored rather than scored low, so the caller keeps those
     * documents instead of silently dropping them.
     */
    public Scored score(String topic, List<Item> docs) {
        Map<String, Double> scores = new LinkedHashMap<>();
        int failures = 0;
        for (int start = 0; start < docs.size(); start += BATCH) {
            List<Item> batch = docs.subList(start, Math.min(start + BATCH, docs.size()));
            Map<Integer, Double> byIndex;
            try {
                byIndex = parse(ollama.chat(List.of(Map.of("role", "user", "content", prompt(topic, batch))),
                        ollama.chatModel(), true));
            } catch (RuntimeException error) {
                failures += batch.size();
                continue;
            }
            for (int i = 0; i < batch.size(); i++) {
                Double value = byIndex.get(i + 1);
                if (value == null) {
                    failures++;
                    continue;
                }
                scores.put(batch.get(i).key(), Math.max(0.0, Math.min(1.0, value)));
            }
        }
        return new Scored(scores, failures);
    }

    /** The question one batch is asked: the topic, then every document under its own number. */
    private static String prompt(String topic, List<Item> batch) {
        StringBuilder text = new StringBuilder();
        text.append("TOPIC: ").append(topic).append("\n\nDOCUMENTS\n");
        for (int i = 0; i < batch.size(); i++) {
            Item item = batch.get(i);
            String snippet = item.snippet() == null ? "" : item.snippet();
            if (snippet.length() > 240) {
                snippet = snippet.substring(0, 240);
            }
            text.append(i + 1).append(". ").append(item.title()).append('\n')
                    .append("   ").append(snippet).append('\n');
        }
        text.append("\nScore every document from 0 to 1 for how strongly it is about the topic ")
                .append(topic).append(":\n")
                .append("1.0 - squarely about the topic\n")
                .append("0.6 - clearly about the topic, and it is a real part of the document\n")
                .append("0.4 - about the topic only in passing\n")
                .append("0.1 - a word of the topic appears, but the document is about something else entirely\n")
                .append("Return {\"scores\":[{\"i\":1,\"score\":0.9}]} with exactly one entry per ")
                .append("document, in order. No prose.");
        return text.toString();
    }

    /** The scores the answer carries, by the number the document was listed under. */
    private Map<Integer, Double> parse(String raw) {
        Map<Integer, Double> byIndex = new LinkedHashMap<>();
        int open = raw.indexOf('{');
        int close = raw.lastIndexOf('}');
        if (open < 0 || close <= open) {
            return byIndex;
        }
        try {
            JsonNode scores = mapper.readTree(raw.substring(open, close + 1)).path("scores");
            for (JsonNode row : scores) {
                int index = row.has("i") ? row.path("i").asInt(0) : row.path("index").asInt(0);
                double score = row.path("score").asDouble(Double.NaN);
                if (index > 0 && !Double.isNaN(score)) {
                    byIndex.put(index, score);
                }
            }
        } catch (Exception ignored) {
            // an answer that is not JSON scores nothing, so the caller keeps those documents
        }
        return byIndex;
    }
}
