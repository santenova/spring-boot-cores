package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.Persona;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Mirrors the persona registry into Elasticsearch, so personas can be found and compared by
 * meaning rather than by id. Each persona is stored with a dense_vector built from its
 * expertise areas and tags - the same fields persona routing scores - so the index answers a
 * kNN query with the voices that cover a topic.
 */
@Service
public class PersonaIndexer {

    /** The index every imported persona is written to; created on first import. */
    public static final String INDEX = "knowledge_personas";

    private static final Logger log = LoggerFactory.getLogger(PersonaIndexer.class);

    private final EsClient es;
    private final EmbeddingService embeddings;
    private final ObjectMapper mapper;

    /** Wires the cluster, the embedding model and the JSON writer the bulk payload needs. */
    public PersonaIndexer(EsClient es, EmbeddingService embeddings, ObjectMapper mapper) {
        this.es = es;
        this.embeddings = embeddings;
        this.mapper = mapper;
    }

    /**
     * Writes the given personas to the persona index, one bulk request, and answers with a log
     * line. Nothing here may fail the import: the registry is what chat needs, so a cluster
     * that is down or a model that cannot embed is reported in the line instead of thrown.
     */
    public String index(List<Persona> personas) {
        if (personas == null || personas.isEmpty()) {
            return "";
        }
        try {
            ensure();
            StringBuilder payload = new StringBuilder();
            int vectors = 0;
            boolean embedding = true;
            for (Persona persona : personas) {
                Map<String, Object> doc = document(persona);
                String text = vectorText(persona);
                if (embedding && !text.isBlank()) {
                    try {
                        doc.put("embedding", embeddings.embed(text));
                        vectors++;
                    } catch (RuntimeException error) {
                        // One failure means the host or the model is unavailable, so the rest of
                        // the import is not left waiting out a timeout per persona
                        embedding = false;
                        log.warn("Personas indexed without vectors: {}", error.getMessage());
                    }
                }
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("_index", INDEX);
                meta.put("_id", persona.id());
                payload.append(mapper.writeValueAsString(Map.of("index", meta))).append('\n')
                        .append(mapper.writeValueAsString(doc)).append('\n');
            }
            es.require(es.ndjson("/_bulk?refresh=true", payload.toString()), "Bulk index personas");
            return "indexed " + personas.size() + " persona(s) into " + INDEX + ", " + vectors
                    + " with a vector from expertise areas and tags (" + embeddings.dims() + "d)";
        } catch (IOException error) {
            return "persona index skipped: " + error.getMessage();
        } catch (RuntimeException error) {
            return "persona index skipped: " + error.getMessage();
        }
    }

    /**
     * How many personas the index already holds: 0 when it is missing, or when the cluster does
     * not answer. The startup import only asks whether it is populated, so a cluster that is down
     * must read as empty rather than fail the boot.
     */
    public long count() {
        try {
            EsClient.EsResponse answer = es.raw("GET", "/" + EsClient.enc(INDEX) + "/_count", null);
            if (!answer.ok() || answer.body() == null) {
                return 0;
            }
            return answer.body().path("count").asLong(0);
        } catch (RuntimeException error) {
            return 0;
        }
    }

    /** Removes one persona from the index, so a deleted voice cannot be found by a kNN query. */
    public void remove(String id) {
        try {
            es.raw("DELETE", "/" + EsClient.enc(INDEX) + "/_doc/" + EsClient.enc(id) + "?refresh=true", null);
        } catch (RuntimeException error) {
            log.warn("Persona {} stayed in {}: {}", id, INDEX, error.getMessage());
        }
    }

    /**
     * The personas closest to the given text by meaning: the text is embedded and the index is
     * asked for its k nearest neighbours, best first. An empty list means the index holds no
     * vector to compare with, which is the signal to route without it.
     */
    public List<Match> nearest(String text, int k) {
        List<Match> matches = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return matches;
        }
        int limit = Math.max(1, k);
        double[] vector;
        try {
            vector = embeddings.embed(text);
        } catch (RuntimeException error) {
            log.debug("No prompt vector, routing falls back: {}", error.getMessage());
            return matches;
        }
        Map<String, Object> knn = new LinkedHashMap<>();
        knn.put("field", "embedding");
        knn.put("query_vector", vector);
        knn.put("k", limit);
        knn.put("num_candidates", Math.max(limit * 10, 100));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("knn", knn);
        body.put("size", limit);
        body.put("_source", List.of("persona_id"));
        try {
            JsonNode answer = es.post("/" + EsClient.enc(INDEX) + "/_search", body);
            for (JsonNode hit : answer.path("hits").path("hits")) {
                String id = hit.path("_source").path("persona_id").asText(hit.path("_id").asText(""));
                if (!id.isBlank()) {
                    matches.add(new Match(id, hit.path("_score").asDouble(0)));
                }
            }
        } catch (RuntimeException error) {
            log.debug("Persona index not searchable, routing falls back: {}", error.getMessage());
        }
        return matches;
    }

    /**
     * Creates the index on first use, and adds the vector field to an index that predates it.
     * The width is the model's own, probed by the embedding service, so the field can never be
     * written at the wrong width.
     */
    private void ensure() {
        Map<String, Object> vector = vectorField();
        if (es.raw("HEAD", "/" + EsClient.enc(INDEX), null).status() != 200) {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("persona_id", Map.of("type", "keyword"));
            properties.put("name", Map.of("type", "text"));
            properties.put("description", Map.of("type", "text"));
            properties.put("tone", Map.of("type", "keyword"));
            properties.put("category", Map.of("type", "keyword"));
            properties.put("icon", Map.of("type", "keyword"));
            properties.put("source", Map.of("type", "keyword"));
            properties.put("expertise_areas", Map.of("type", "keyword"));
            properties.put("tags", Map.of("type", "keyword"));
            properties.put("embedding", vector);
            EsClient.EsResponse created = es.raw("PUT", "/" + EsClient.enc(INDEX),
                    Map.of("mappings", Map.of("properties", properties)));
            if (!created.ok()) {
                throw new ApiException(created.status(),
                        "Could not create " + INDEX + ": " + EsClient.reason(created.body()));
            }
            return;
        }
        es.raw("PUT", "/" + EsClient.enc(INDEX) + "/_mapping", Map.of("properties", Map.of("embedding", vector)));
    }

    /** The dense_vector field, at the model's own width and compared by cosine. */
    private Map<String, Object> vectorField() {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "dense_vector");
        field.put("dims", embeddings.dims());
        field.put("index", true);
        field.put("similarity", "cosine");
        return field;
    }

    /** One persona as the index stores it: the id and the fields a route reads, no directive. */
    private static Map<String, Object> document(Persona persona) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("persona_id", persona.id());
        doc.put("name", persona.name());
        doc.put("description", persona.description());
        doc.put("tone", persona.tone());
        doc.put("category", persona.category());
        doc.put("icon", persona.icon());
        doc.put("expertise_areas", persona.expertiseAreas());
        doc.put("tags", persona.tags());
        doc.put("source", persona.source());
        return doc;
    }

    /** The text the vector is built from: the expertise areas, then the tags. */
    private static String vectorText(Persona persona) {
        StringBuilder text = new StringBuilder();
        if (persona.expertiseAreas() != null && !persona.expertiseAreas().isEmpty()) {
            text.append(String.join(", ", persona.expertiseAreas()));
        }
        if (persona.tags() != null && !persona.tags().isEmpty()) {
            if (!text.isEmpty()) {
                text.append(", ");
            }
            text.append(String.join(", ", persona.tags()));
        }
        return text.toString();
    }

    /** One persona the text is close to, by id, with the similarity the cluster reported. */
    public record Match(String id, double score) {
    }
}
