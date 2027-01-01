package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.IngestRequest;
import com.tactical.core.api.Dtos.IngestResult;
import com.tactical.core.config.TacticalProperties;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Core ingestion: expand a topic into terms, search every source index once per term, merge the
 * matches, optionally score them against the topic as it was asked, tag each document, embed it
 * and bulk index it into the core.
 */
@Service
public class IngestService {

    /** A run that embeds stops collecting here: every document costs one model call. */
    private static final int EMBED_HIT_LIMIT = 500;

    private static final class Doc {
        String key;
        String title;
        String url;
        String snippet;
        final Set<String> tags = new LinkedHashSet<>();
        double[] vector;
        String hash;
    }

    private final EsClient es;
    private final OllamaClient ollama;
    private final IndexService index;
    private final EmbeddingService embeddings;
    private final TacticalProperties props;
    private final ObjectMapper mapper;
    private final RelevanceService relevance;

    /** Wires both hosts, the core metadata, the embedding model, the JSON mapper and the relevance pass. */
    public IngestService(EsClient es, OllamaClient ollama, IndexService index, EmbeddingService embeddings,
                         TacticalProperties props, ObjectMapper mapper, RelevanceService relevance) {
        this.es = es;
        this.ollama = ollama;
        this.index = index;
        this.embeddings = embeddings;
        this.props = props;
        this.mapper = mapper;
        this.relevance = relevance;
    }

    /** Expands each topic, harvests matches, embeds them and bulk indexes the core. */
    public IngestResult run(IngestRequest request) {
        List<String> queries = request.queries() == null ? List.of() : request.queries();
        if (queries.isEmpty()) {
            throw new ApiException(400, "At least one query is required");
        }
        boolean expand = request.expandQueries() == null || request.expandQueries();
        boolean withVectors = request.embed() == null || request.embed();
        int wideNet = request.resultLimit() == null
                ? props.search().wideNetLimit()
                : Math.min(Math.max(request.resultLimit(), 1), 10000);
        String indexName = index.coreIndex(request.coreName());
        List<String> log = new ArrayList<>();

        // A request that names its sources reads those alone: a run pointed at one index stays on
        // that index whatever else the cluster holds, which is what a repeatable test needs
        List<String> sourceIndices = namedSources(request.sourceIndices());
        if (sourceIndices.isEmpty()) {
            sourceIndices = index.sourceIndices();
        }
        if (sourceIndices.isEmpty()) {
            throw new ApiException(404, "No source indices to ingest from - add documents to Elasticsearch first");
        }
        log.add("Source indices: " + sourceIndices.size()
                + (sourceIndices.size() <= 3 ? " " + sourceIndices : ""));
        log.add("Target core: " + indexName + " (" + index.ensureIndex(indexName, withVectors) + ")");
        if (withVectors) {
            IndexService.EnsureResult ensured = index.ensureEmbeddingField(indexName, embeddings.dims());
            log.add(ensured.ok()
                    ? "Vector field ready (" + embeddings.dims() + "d, " + ensured.mode() + ")"
                    : "Vector field NOT added: " + ensured.error());
        }

        boolean relevanceCheck = Boolean.TRUE.equals(request.relevanceCheck());
        double threshold = request.relevanceThreshold() == null
                ? RelevanceService.DEFAULT_THRESHOLD
                : Math.min(Math.max(request.relevanceThreshold(), 0.0), 1.0);
        int filtered = 0;

        Map<String, Doc> collected = new LinkedHashMap<>();
        for (String raw : queries) {
            String query = raw == null ? "" : raw.trim();
            if (query.isEmpty()) {
                continue;
            }
            List<String> terms = expand ? expandQuery(query, log) : List.of(query);
            // Every expanded term is searched on its own, so a term that returns a great many
            // documents cannot crowd the others out of one shared result page. The matches are
            // merged on their address, so a document hit by three terms is kept once
            Map<String, Doc> found = new LinkedHashMap<>();
            for (String term : terms) {
                int before = found.size();
                for (Doc doc : searchTerm(sourceIndices, term, wideNet)) {
                    found.putIfAbsent(doc.key, doc);
                }
                log.add("  \"" + term + "\": " + (found.size() - before) + " new");
            }
            List<Doc> matches = new ArrayList<>(found.values());

            // The optional relevance pass: the combined matches are scored against the topic the
            // caller asked for - the query before it was expanded - and only what clears the
            // threshold goes on to be tagged and indexed
            if (relevanceCheck && !matches.isEmpty()) {
                List<RelevanceService.Item> items = new ArrayList<>();
                for (Doc doc : matches) {
                    items.add(new RelevanceService.Item(doc.key, doc.title, doc.snippet));
                }
                RelevanceService.Scored scored = relevance.score(query, items);
                if (scored.failures() > 0) {
                    log.add("  " + scored.failures() + " documents could not be scored - kept rather than dropped");
                }
                List<Doc> passing = new ArrayList<>();
                for (Doc doc : matches) {
                    Double score = scored.scores().get(doc.key);
                    if (score == null || score >= threshold) {
                        passing.add(doc);
                    }
                }
                filtered += matches.size() - passing.size();
                log.add("  relevance (min " + threshold + "): " + passing.size() + " kept, "
                        + (matches.size() - passing.size()) + " filtered");
                matches = passing;
            }

            int added = 0;
            for (Doc doc : matches) {
                if (collected.containsKey(doc.key)) {
                    continue;
                }
                // Five of the document's own keywords: a document matched on real content clears
                // the four-tag bar synthesis sets, while a thin snippet still stays below it
                doc.tags.addAll(Keywords.top(doc.snippet, 5));
                collected.put(doc.key, doc);
                added++;
            }
            log.add("[" + query + "] " + matches.size() + " matched, " + added + " new");
        }

        // Embedding is one model call per document, so a run that asks for vectors stops at 500
        // hits: a wide net over a dozen expanded terms would otherwise mean thousands of calls
        if (withVectors && collected.size() > EMBED_HIT_LIMIT) {
            Map<String, Doc> capped = new LinkedHashMap<>();
            for (Map.Entry<String, Doc> entry : collected.entrySet()) {
                if (capped.size() >= EMBED_HIT_LIMIT) {
                    break;
                }
                capped.put(entry.getKey(), entry.getValue());
            }
            log.add("Embedding: limited to the first " + EMBED_HIT_LIMIT + " of " + collected.size()
                    + " hits, because every document costs one model call");
            collected = capped;
        }

        // The tags are the document's own keywords, never the query: a document whose snippet
        // yields none has no topic to navigate by, so it is skipped rather than indexed untagged
        // - unless the caller switched the skip off
        boolean skipOneTag = request.skipSingleTag() == null || request.skipSingleTag();
        List<Doc> docs = new ArrayList<>();
        for (Doc doc : collected.values()) {
            if (!skipOneTag || !doc.tags.isEmpty()) {
                docs.add(doc);
            }
        }
        int untagged = collected.size() - docs.size();
        if (skipOneTag && untagged > 0) {
            log.add("Skipped " + untagged + " documents that yielded no tag");
        }
        // A document whose content hash is already stored in the core is left alone: only what
        // changed is embedded and written again, so a rebuild costs the delta, not the wide net
        Map<String, String> stored = storedHashes(indexName, docs);
        List<Doc> changed = new ArrayList<>();
        int unchanged = 0;
        for (Doc doc : docs) {
            doc.hash = hash(doc);
            if (doc.hash.equals(stored.get(docId(doc)))) {
                unchanged++;
                continue;
            }
            changed.add(doc);
        }
        if (unchanged > 0) {
            log.add("Skipped " + unchanged + " unchanged documents - only what changed is re-embedded");
        }
        int vectors = 0;
        if (withVectors) {
            for (Doc doc : changed) {
                try {
                    doc.vector = embeddings.embed(embeddingText(doc));
                    vectors++;
                } catch (RuntimeException error) {
                    log.add("  vector failed for " + doc.title + ": " + error.getMessage());
                }
            }
        }
        int[] counts = bulk(indexName, changed);
        log.add("Indexed " + counts[0] + ", rejected " + counts[1] + ", vectors " + vectors);
        return new IngestResult(indexName, log, counts[0], counts[1], vectors, filtered);
    }

    /** Asks the model for synonyms and sub-fields; a failure falls back to the plain query. */
    private List<String> expandQuery(String query, List<String> log) {
        String prompt = "You are a search query expansion expert. Given the topic \"" + query + "\", return a JSON object "
                + "with a terms array of 10-14 search terms in two groups: 1) synonyms and related concepts, "
                + "2) named branches, varieties or sub-fields of this exact topic. Concrete established terms only.\n"
                + "Format: {\"terms\": [\"term1\", \"term2\"]}";
        try {
            String raw = ollama.chat(List.of(Map.of("role", "user", "content", prompt)),
                    ollama.chatModel(), true);
            Object plain = mapper.convertValue(mapper.readTree(raw), Object.class);
            List<String> cleaned = new ArrayList<>();
            for (String term : Keywords.flatten(plain, new ArrayList<>())) {
                String value = Keywords.cleanTerm(term);
                if (!value.isBlank()) {
                    cleaned.add(value);
                }
            }
            List<String> terms = Keywords.dedupe(cleaned);
            if (terms.size() > 14) {
                terms = new ArrayList<>(terms.subList(0, 14));
            }
            if (terms.isEmpty()) {
                return List.of(query);
            }
            log.add("  expanded into " + terms.size() + " terms");
            List<String> all = new ArrayList<>();
            all.add(query);
            all.addAll(terms);
            return all;
        } catch (RuntimeException | IOException error) {
            log.add("  expansion failed (" + error.getMessage() + ") - using the plain query");
            return List.of(query);
        }
    }

    /** The sources a request names, cleaned of blanks and repeats; empty when it names none. */
    private static List<String> namedSources(List<String> requested) {
        List<String> out = new ArrayList<>();
        if (requested == null) {
            return out;
        }
        for (String name : requested) {
            if (name == null) {
                continue;
            }
            for (String part : name.split(",")) {
                String index = part.trim();
                if (!index.isEmpty() && !out.contains(index)) {
                    out.add(index);
                }
            }
        }
        return out;
    }

    /** Searches every source index for one term and normalises the hits into documents. */
    private List<Doc> searchTerm(List<String> sourceIndices, String term, int limit) {
        String cleaned = Keywords.cleanTerm(term);
        if (cleaned.isBlank()) {
            return List.of();
        }
        Map<String, Object> queryString = new LinkedHashMap<>();
        queryString.put("query", cleaned);
        queryString.put("default_operator", "OR");
        queryString.put("fuzziness", "AUTO");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", limit);
        body.put("query", Map.of("query_string", queryString));
        body.put("_source", true);

        JsonNode json = es.post("/" + String.join(",", sourceIndices) + "/_search", body);
        List<Doc> docs = new ArrayList<>();
        for (JsonNode hit : json.path("hits").path("hits")) {
            JsonNode source = hit.path("_source");
            String id = hit.path("_id").asText("");
            String indexName = hit.path("_index").asText("");
            String title = Keywords.firstText(source, "title", "name", "subject", "headline");
            if (title.isBlank()) {
                title = id;
            }
            String url = Keywords.firstText(source, "url", "link", "source", "uri");
            if (url.isBlank()) {
                url = "es://" + indexName + "/" + id;
            }
            String snippet = Keywords.firstText(source, "snippet", "content", "body", "text",
                    "description", "summary");
            if (snippet.length() > 300) {
                snippet = snippet.substring(0, 300);
            }
            Doc doc = new Doc();
            doc.key = url;
            doc.title = title.length() > 200 ? title.substring(0, 200) : title;
            doc.url = url;
            doc.snippet = snippet;
            docs.add(doc);
        }
        return docs;
    }

    /** Title, snippet and tags together, so a document is reachable by every topic it matched. */
    private String embeddingText(Doc doc) {
        return doc.title + " - " + doc.snippet + " - " + String.join(", ", doc.tags);
    }

    /** Bulk indexes the documents and returns the accepted and rejected counts. */
    private int[] bulk(String indexName, List<Doc> docs) {
        if (docs.isEmpty()) {
            return new int[]{0, 0};
        }
        StringBuilder payload = new StringBuilder();
        for (Doc doc : docs) {
            Map<String, Object> action = Map.of("index",
                    Map.of("_index", indexName, "_id", docId(doc)));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("query", doc.tags.isEmpty() ? "" : doc.tags.iterator().next());
            body.put("tags", new ArrayList<>(doc.tags));
            body.put("title", doc.title);
            body.put("url", doc.url);
            body.put("snippet", doc.snippet);
            body.put("scraped_at", Instant.now().toString());
            body.put("content_hash", doc.hash);
            if (doc.vector != null) {
                body.put("embedding", doc.vector);
            }
            try {
                payload.append(mapper.writeValueAsString(action)).append('\n')
                        .append(mapper.writeValueAsString(body)).append('\n');
            } catch (IOException error) {
                throw new ApiException(500, "Could not serialise a bulk request");
            }
        }
        JsonNode json = es.require(es.ndjson("/_bulk", payload.toString()), "Bulk index");
        int ok = 0;
        int failed = 0;
        for (JsonNode item : json.path("items")) {
            int status = item.path("index").path("status").asInt(0);
            if (status >= 200 && status < 300) {
                ok++;
            } else {
                failed++;
            }
        }
        return new int[]{ok, failed};
    }

    /**
     * The content hashes already stored in the core, by document id. A core that does not exist
     * yet, or a cluster that cannot be read, answers with none, so nothing is skipped then.
     */
    private Map<String, String> storedHashes(String indexName, List<Doc> docs) {
        Map<String, String> hashes = new LinkedHashMap<>();
        if (docs.isEmpty() || es.raw("HEAD", "/" + EsClient.enc(indexName), null).status() != 200) {
            return hashes;
        }
        List<String> ids = new ArrayList<>();
        for (Doc doc : docs) {
            ids.add(docId(doc));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", ids.size());
        body.put("_source", List.of("content_hash"));
        body.put("query", Map.of("ids", Map.of("values", ids)));
        try {
            JsonNode json = es.post("/" + EsClient.enc(indexName) + "/_search", body);
            for (JsonNode hit : json.path("hits").path("hits")) {
                hashes.put(hit.path("_id").asText(""), hit.path("_source").path("content_hash").asText(""));
            }
        } catch (RuntimeException error) {
            return hashes;
        }
        return hashes;
    }

    /** A hash of what the core stores of one document: its title and its snippet. */
    private static String hash(Doc doc) {
        String text = doc.title + "|" + doc.snippet;
        long value = 0xcbf29ce484222325L;
        for (int i = 0; i < text.length(); i++) {
            value ^= text.charAt(i);
            value *= 0x100000001b3L;
        }
        return Long.toUnsignedString(value, 16);
    }

    /** Stable id from the document address, so a document hit by several queries is updated. */
    private String docId(Doc doc) {
        int hash = 5381;
        for (int i = 0; i < doc.key.length(); i++) {
            hash = ((hash << 5) + hash) + doc.key.charAt(i);
        }
        return "doc_" + Integer.toUnsignedString(hash, 36);
    }
}
