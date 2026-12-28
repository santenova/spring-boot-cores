package com.tactical.core.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * The results of the persona network funnelled into documents. A turn that answers a request is also
 * a file: the prompt, the answer, the plan with the personas behind it, every handoff, the projects
 * it produced, the version of the ideas it belongs to, and where the time went - written once, as the
 * turn closes, into knowledge_network_documents under the turn id. The same document is what GET
 * /api/network/documents lists, what GET /api/network/documents/{id} reads back, and what GET
 * /api/network/documents/{id}/download hands out as markdown, JSON or plain text.
 *
 * The file is a record of the turn, never a dependency of it: a write that fails is logged and the
 * caller still gets its answer. tactical.network.documents-enabled turns it off.
 */
@Service
public class NetworkDocuments {

    /** Where the documents are kept. */
    public static final String INDEX = "knowledge_network_documents";

    private static final Logger log = LoggerFactory.getLogger(NetworkDocuments.class);

    private final EsClient es;
    private final ObjectMapper mapper;
    private final boolean enabled;

    /** Wires the cluster and the switch that files a turn. */
    public NetworkDocuments(EsClient es, ObjectMapper mapper, Environment env) {
        this.es = es;
        this.mapper = mapper;
        this.enabled = env.getProperty("tactical.network.documents-enabled", Boolean.class, true);
    }

    /**
     * Files one finished turn and answers the document id it was written under. The id follows the
     * turn, so filing the same turn twice replaces its document instead of copying it.
     */
    public String file(PersonaNetwork.Result result, String prompt, String turn) {
        if (!enabled || result == null) {
            return "";
        }
        try {
            String id = text(turn).isEmpty()
                    ? "doc_" + Instant.now().toEpochMilli()
                    : "doc_" + text(turn);
            Map<String, Object> version = result.version() == null ? Map.of() : result.version();
            List<Map<String, Object>> projects = result.projects() == null ? List.of() : result.projects();
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("id", id);
            doc.put("turn", text(turn));
            doc.put("conversation", text(result.conversation()));
            doc.put("title", title(prompt, result.answer()));
            doc.put("prompt", clip(prompt, 4000));
            doc.put("answer", result.answer());
            doc.put("persona", text(result.persona()));
            doc.put("persona_name", text(result.personaName()));
            doc.put("model", text(result.model()));
            doc.put("endpoint", text(result.endpoint()));
            doc.put("tookMs", result.tookMs());
            doc.put("personas", result.personas());
            doc.put("plan", planRows(result));
            doc.put("handoffs", handoffRows(result));
            doc.put("projects", projects);
            doc.put("project_count", projects.size());
            doc.put("prompt_fingerprint", version.getOrDefault("prompt_fingerprint", ""));
            doc.put("run_version", version.getOrDefault("run_version", 0));
            doc.put("evolution_generation", version.getOrDefault("evolution_generation", 0));
            doc.put("created_at", Instant.now().getEpochSecond());
            String markdownBody = markdown(doc, result);
            doc.put("markdown", markdownBody);
            doc.put("json", json(PersonaNetwork.describe(result)));
            doc.put("chars", markdownBody.length());
            es.raw("PUT", "/" + INDEX + "/_doc/" + EsClient.enc(id), doc);
            return id;
        } catch (RuntimeException error) {
            log.warn("A network turn could not be filed as a document: {}", error.getMessage());
            return "";
        }
    }

    /**
     * The documents filed, newest first: one conversation's, one prompt's ideas or all of them, each
     * row carrying its id and the address its file is fetched from. The stored markdown and JSON are
     * left out of the list - a listing reads metadata, the download reads the document.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> list(String conversation, String fingerprint, Integer limit) {
        int size = limit == null || limit <= 0 ? 50 : Math.min(limit, 500);
        List<Map<String, Object>> filters = new ArrayList<>();
        if (!text(conversation).isEmpty()) {
            filters.add(Map.of("term", Map.of("conversation.keyword", text(conversation))));
        }
        if (!text(fingerprint).isEmpty()) {
            filters.add(Map.of("term", Map.of("prompt_fingerprint.keyword", text(fingerprint))));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", size);
        body.put("sort", List.of(Map.of("created_at", Map.of("order", "desc"))));
        body.put("query", filters.isEmpty()
                ? Map.of("match_all", Map.of())
                : Map.of("bool", Map.of("filter", filters)));
        body.put("_source", Map.of("excludes", List.of("markdown", "json")));
        List<Map<String, Object>> documents = new ArrayList<>();
        long total = 0L;
        EsClient.EsResponse response = es.raw("POST", "/" + INDEX + "/_search", body);
        if (response.ok()) {
            total = response.body().path("hits").path("total").path("value").asLong(0);
            for (JsonNode hit : response.body().path("hits").path("hits")) {
                Map<String, Object> row = mapper.convertValue(
                        hit.has("_source") ? hit.path("_source") : hit, Map.class);
                row.put("id", hit.path("_id").asText(text(row.get("id"))));
                row.put("download", "/api/network/documents/" + row.get("id") + "/download?format=md");
                documents.add(row);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("object", "list");
        out.put("index", INDEX);
        out.put("total", total);
        out.put("count", documents.size());
        out.put("data", documents);
        out.put("note", "One row per finished network turn, newest first. download is the address of its "
                + "markdown file; add format=json or format=txt for the other two. Filter with "
                + "conversation or promptFingerprint.");
        return out;
    }

    /** One document: the turn's prompt, answer, plan, handoffs and projects, with its file addresses. */
    public Map<String, Object> get(String id) {
        Map<String, Object> doc = source(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("object", "network.document");
        out.put("id", id);
        out.putAll(doc);
        out.put("download", "/api/network/documents/" + id + "/download?format=md");
        out.put("download_json", "/api/network/documents/" + id + "/download?format=json");
        out.put("download_text", "/api/network/documents/" + id + "/download?format=txt");
        return out;
    }

    /**
     * One document as a file: format=md (default) is the markdown it was filed as, format=json the
     * whole turn, format=txt the same content without the markup. The file is named after the turn,
     * so a browser saves it instead of rendering it.
     */
    public File download(String id, String format) {
        Map<String, Object> doc = source(id);
        String stem = text(doc.get("turn")).isEmpty() ? id : text(doc.get("turn"));
        String filename = "network-" + stem.replaceAll("[^A-Za-z0-9._-]", "-");
        String wanted = text(format).toLowerCase(Locale.ROOT);
        if ("json".equals(wanted)) {
            String body = text(doc.get("json"));
            return new File(filename + ".json", "application/json", body.isEmpty() ? json(doc) : body);
        }
        if ("txt".equals(wanted) || "text".equals(wanted)) {
            return new File(filename + ".txt", "text/plain", plain(doc));
        }
        String body = text(doc.get("markdown"));
        return new File(filename + ".md", "text/markdown", body.isEmpty() ? markdown(doc, null) : body);
    }

    /** One stored document, or 404 when the id was never filed. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> source(String id) {
        EsClient.EsResponse response = es.raw("GET", "/" + INDEX + "/_doc/" + EsClient.enc(id), null);
        if (response.status() == 404) {
            throw new ApiException(404, "No network document with id " + id);
        }
        JsonNode body = es.require(response, "GET " + INDEX + "/" + id);
        return mapper.convertValue(body.path("_source"), Map.class);
    }

    /** The document as one markdown file: what was asked, what came back, and how it was reached. */
    private String markdown(Map<String, Object> doc, PersonaNetwork.Result result) {
        StringBuilder out = new StringBuilder();
        out.append("# ").append(text(doc.get("title"))).append('\n').append('\n');
        out.append("- **Turn:** ").append(text(doc.get("turn"))).append('\n');
        out.append("- **Conversation:** ").append(text(doc.get("conversation"))).append('\n');
        out.append("- **Persona:** ").append(text(doc.get("persona_name")))
                .append(" (").append(text(doc.get("persona"))).append(')').append('\n');
        out.append("- **Model:** ").append(text(doc.get("model")))
                .append(" on ").append(text(doc.get("endpoint"))).append('\n');
        out.append("- **Took:** ").append(seconds(doc.get("tookMs"))).append('\n');
        out.append("- **Ideas:** run ").append(text(doc.get("run_version")))
                .append(" / generation ").append(text(doc.get("evolution_generation")));
        if (!text(doc.get("prompt_fingerprint")).isEmpty()) {
            out.append(" (fingerprint ").append(text(doc.get("prompt_fingerprint"))).append(')');
        }
        out.append('\n');
        out.append("- **Filed:** ").append(Instant.ofEpochSecond(number(doc.get("created_at")))).append('\n');
        out.append('\n');

        out.append("## Prompt").append('\n').append('\n').append(text(doc.get("prompt"))).append('\n').append('\n');
        out.append("## Answer").append('\n').append('\n').append(text(doc.get("answer"))).append('\n').append('\n');

        List<Map<String, Object>> plan = rows(doc.get("plan"));
        if (!plan.isEmpty()) {
            out.append("## Plan").append('\n').append('\n');
            out.append("| # | Subtask | Persona | Mode | Needs |").append('\n');
            out.append("|---|---|---|---|---|").append('\n');
            int n = 0;
            for (Map<String, Object> row : plan) {
                n++;
                out.append("| ").append(n)
                        .append(" | ").append(cell(row.get("title")))
                        .append(" | ").append(cell(row.get("persona")))
                        .append(" | ").append(cell(row.get("mode")))
                        .append(" | ").append(cell(row.get("needs")))
                        .append(" |").append('\n');
            }
            out.append('\n');
        }

        List<Map<String, Object>> handoffs = rows(doc.get("handoffs"));
        if (!handoffs.isEmpty()) {
            out.append("## Handoffs").append('\n').append('\n');
            for (Map<String, Object> row : handoffs) {
                out.append("- **").append(text(row.get("from"))).append(" -> ").append(text(row.get("to")))
                        .append("** (").append(text(row.get("subtask"))).append("): ")
                        .append(text(row.get("summary"))).append('\n');
            }
            out.append('\n');
        }

        List<Map<String, Object>> projects = rows(doc.get("projects"));
        if (!projects.isEmpty()) {
            out.append("## Projects").append('\n').append('\n');
            int n = 0;
            for (Map<String, Object> project : projects) {
                n++;
                out.append("### ").append(n).append(". ").append(text(project.get("title")))
                        .append('\n').append('\n');
                for (String field : List.of("partnership", "win_win", "summary")) {
                    String value = text(project.get(field));
                    if (!value.isEmpty()) {
                        out.append("- **").append(label(field)).append(":** ").append(value).append('\n');
                    }
                }
                for (String field : List.of("requirements", "start", "actions")) {
                    List<String> items = strings(project.get(field));
                    if (items.isEmpty()) {
                        continue;
                    }
                    out.append('\n').append("**").append(label(field)).append("**").append('\n').append('\n');
                    for (String item : items) {
                        out.append("- ").append(item).append('\n');
                    }
                }
                out.append('\n');
            }
        }

        if (result != null && result.segments() != null && !result.segments().isEmpty()) {
            out.append("## Where the time went").append('\n').append('\n');
            for (PersonaNetwork.Segment segment : result.segments()) {
                out.append("- ").append(segment.name()).append(": ")
                        .append(segment.ms()).append(" ms").append('\n');
            }
            out.append('\n');
        }

        out.append("---").append('\n').append('\n')
                .append("Filed by tactical-core. Fetch this file again: GET /api/network/documents/")
                .append(text(doc.get("id"))).append("/download?format=md").append('\n');
        return out.toString();
    }

    /** The same document without the markup, for a terminal or a plain text mail. */
    private String plain(Map<String, Object> doc) {
        StringBuilder out = new StringBuilder();
        out.append(text(doc.get("title"))).append('\n').append('\n');
        out.append("Turn: ").append(text(doc.get("turn"))).append('\n');
        out.append("Conversation: ").append(text(doc.get("conversation"))).append('\n');
        out.append("Persona: ").append(text(doc.get("persona_name"))).append('\n');
        out.append("Model: ").append(text(doc.get("model"))).append('\n').append('\n');
        out.append("PROMPT").append('\n').append(text(doc.get("prompt"))).append('\n').append('\n');
        out.append("ANSWER").append('\n').append(text(doc.get("answer"))).append('\n').append('\n');
        List<Map<String, Object>> plan = rows(doc.get("plan"));
        if (!plan.isEmpty()) {
            out.append("PLAN").append('\n');
            int n = 0;
            for (Map<String, Object> row : plan) {
                n++;
                out.append(n).append(". ").append(text(row.get("persona")))
                        .append(" (").append(text(row.get("mode"))).append("): ")
                        .append(text(row.get("title"))).append('\n');
            }
            out.append('\n');
        }
        List<Map<String, Object>> handoffs = rows(doc.get("handoffs"));
        if (!handoffs.isEmpty()) {
            out.append("HANDOFFS").append('\n');
            for (Map<String, Object> row : handoffs) {
                out.append(text(row.get("from"))).append(" -> ").append(text(row.get("to")))
                        .append(": ").append(text(row.get("summary"))).append('\n');
            }
            out.append('\n');
        }
        List<Map<String, Object>> projects = rows(doc.get("projects"));
        if (!projects.isEmpty()) {
            out.append("PROJECTS").append('\n');
            for (Map<String, Object> project : projects) {
                out.append("- ").append(text(project.get("title"))).append('\n');
                String summary = text(project.get("summary"));
                if (!summary.isEmpty()) {
                    out.append("  ").append(summary).append('\n');
                }
                for (String action : strings(project.get("actions"))) {
                    out.append("  * ").append(action).append('\n');
                }
            }
        }
        return out.toString();
    }

    /** The plan of one turn as rows, so it is stored in a shape a query can read. */
    private static List<Map<String, Object>> planRows(PersonaNetwork.Result result) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (PersonaNetwork.Subtask task : result.plan()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", task.id());
            row.put("title", task.title());
            row.put("persona", task.persona());
            row.put("mode", task.mode());
            row.put("needs", task.needs());
            rows.add(row);
        }
        return rows;
    }

    /** The handoffs of one turn as rows. */
    private static List<Map<String, Object>> handoffRows(PersonaNetwork.Result result) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (PersonaNetwork.Handoff handoff : result.handoffs()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("from", handoff.from());
            row.put("to", handoff.to());
            row.put("subtask", handoff.subtask());
            row.put("summary", handoff.summary());
            row.put("chars", handoff.chars());
            rows.add(row);
        }
        return rows;
    }

    /** One document as a file: its name, the type it is served as and its bytes. */
    public record File(String filename, String contentType, String body) {
    }

    /** The title of a document: the first line of the prompt, or of the answer when none was sent. */
    private static String title(String prompt, String answer) {
        String line = firstLine(prompt);
        if (line.isEmpty()) {
            line = firstLine(answer);
        }
        return line.isEmpty() ? "Network turn" : line;
    }

    private static String firstLine(String value) {
        String text = text(value);
        int cut = text.indexOf('\n');
        String line = cut < 0 ? text : text.substring(0, cut);
        return line.length() > 90 ? line.substring(0, 90).trim() : line.trim();
    }

    /** A table cell: the value, its line breaks closed and its pipes escaped. */
    private static String cell(Object value) {
        String flat = value instanceof List<?> list ? String.join(", ", strings(list)) : text(value);
        return flat.replace("\n", " ").replace("|", "\\|");
    }

    private static String label(String field) {
        return switch (field) {
            case "win_win" -> "Win-win";
            case "start" -> "First moves";
            case "actions" -> "Actions";
            case "requirements" -> "Requirements";
            default -> field.substring(0, 1).toUpperCase(Locale.ROOT) + field.substring(1);
        };
    }

    private static String seconds(Object value) {
        long ms = number(value);
        return String.format(Locale.ROOT, "%.1fs", ms / 1000.0);
    }

    private static long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    /** One list as plain strings, whether it arrived as a list of strings or of objects. */
    private static List<String> strings(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                String text = text(item);
                if (!text.isEmpty()) {
                    out.add(text);
                }
            }
        }
        return out;
    }

    /** One field as the list of rows it was stored as. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object value) {
        if (value instanceof List<?> list) {
            return (List<Map<String, Object>>) list;
        }
        return List.of();
    }

    private String json(Object value) {
        try {
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException error) {
            return "{}";
        }
    }

    /** One text as it is stored: cut to the configured size, its full length kept in chars. */
    private static String clip(String value, int max) {
        String text = value == null ? "" : value;
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
