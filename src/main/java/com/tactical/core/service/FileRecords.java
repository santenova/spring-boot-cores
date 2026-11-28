package com.tactical.core.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns a posted file into records. Only array elements become documents: a JSON body that is
 * the array, or an object carrying one, contributes its elements and never the wrapper. A record
 * that wraps its article in a content object is a wrapper too, and the fields of that element
 * become the document. JSONL and CSV are read as record streams; anything else is split into
 * text documents.
 */
public final class FileRecords {

    private final ObjectMapper mapper;

    /** Binds the JSON reader. */
    public FileRecords(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** Reads the file into records, honouring the requested mode. */
    public List<Map<String, Object>> parse(String filename, String text, String mode, String arrayPath,
                                           List<String> warnings) {
        // A byte order mark from an exported CSV or JSON is not content: it would break the
        // first field name and the JSON reader, so it is dropped before anything looks at it
        String body = text != null && text.startsWith("\uFEFF") ? text.substring(1) : text;
        String split = mode == null || mode.isBlank() ? "auto" : mode.toLowerCase(Locale.ROOT);
        if (!"auto".equals(split)) {
            return textDocs(filename, body, split);
        }
        JsonNode json = singleJsonValue(body);
        List<Map<String, Object>> docs = jsonDocs(json, arrayPath, warnings);
        if (!docs.isEmpty()) {
            return docs;
        }
        // A body that parses as one JSON value is never NDJSON and never CSV, and its wrapper is
        // not a record either: a JSON file with no array to index is refused here, with the way
        // out, instead of being read as a one record stream or split into a nonsense line
        if (json != null) {
            throw new ApiException(400, "The posted JSON carries no array - only array elements are "
                    + "indexed. Name the array with ?array=..., or post the file as CSV");
        }
        List<Map<String, Object>> jsonl = jsonlDocs(body);
        if (!jsonl.isEmpty()) {
            return jsonl;
        }
        List<Map<String, Object>> csv = csvDocs(body, warnings);
        if (!csv.isEmpty()) {
            return csv;
        }
        return textDocs(filename, body, "blocks");
    }

    /**
     * The arrays a JSON object carries at its top level, in document order. An array counts as a
     * record set only when its elements are objects, so a list of tags or ids is left alone.
     */
    public Map<String, JsonNode> topLevelArrays(String text) {
        Map<String, JsonNode> arrays = new LinkedHashMap<>();
        JsonNode root;
        try {
            root = mapper.readTree(text);
        } catch (IOException error) {
            return arrays;
        }
        if (root == null || !root.isObject()) {
            return arrays;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            JsonNode value = entry.getValue();
            if (value.isArray() && value.size() > 0 && holdsRecords(value)) {
                arrays.put(entry.getKey(), value);
            }
        }
        return arrays;
    }

    /** Whether an array holds records: at least one object, or a nested array of them. */
    private static boolean holdsRecords(JsonNode array) {
        for (JsonNode item : array) {
            if (item.isObject() || (item.isArray() && holdsRecords(item))) {
                return true;
            }
        }
        return false;
    }

    /** Applies the field selection, the flattening and the stable id to every record. */
    public List<Map<String, Object>> shaped(List<Map<String, Object>> docs, FileIngestOptions options,
                                            List<String> warnings) {
        List<String> include = patterns(options.include());
        List<String> exclude = patterns(options.exclude());
        String idField = options.idField() == null || options.idField().isBlank() ? null : options.idField().trim();
        List<Map<String, Object>> out = new ArrayList<>();
        int lifted = 0;
        for (Map<String, Object> doc : docs) {
            Map<String, Object> base = unwrapped(doc);
            if (base != doc) {
                lifted++;
            }
            Map<String, Object> next = options.flatten() ? flat(base, "") : new LinkedHashMap<>(base);
            if (!include.isEmpty() || !exclude.isEmpty()) {
                next = select(next, include, exclude);
            }
            if (idField != null) {
                Object id = value(doc, idField);
                if (id != null) {
                    next.put("_id", id);
                }
            }
            out.add(next);
        }
        if (lifted > 0) {
            warnings.add(lifted + " records carried their article in a content object: its fields "
                    + "were stored as the document");
        }
        if (options.flatten()) {
            warnings.add("Nested objects were flattened into dotted field names");
        }
        return out;
    }

    /**
     * The record itself, or - when it wraps its article in a content object - that object's fields
     * lifted over the record's own, so a chunk wrapped one level too often is stored as the article
     * instead of as the wrapper around it. The id is still read from the record as it arrived.
     */
    private Map<String, Object> unwrapped(Map<String, Object> doc) {
        if (!(doc.get("content") instanceof Map<?, ?> inner)) {
            return doc;
        }
        Map<String, Object> out = new LinkedHashMap<>(doc);
        out.remove("content");
        for (Map.Entry<?, ?> entry : inner.entrySet()) {
            out.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return out;
    }

    /** The first character that is not whitespace, or NUL when the body holds none. */
    private static char firstChar(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (!Character.isWhitespace(ch)) {
                return ch;
            }
        }
        return '\0';
    }

    /**
     * The body as one JSON value, or null when it is not JSON. Only a body that opens as an
     * object or an array counts: a CSV whose first cell is quoted or numeric parses as a single
     * JSON scalar, and a stream of values parses as its first value alone, so both are left to
     * the JSONL, CSV and text readers instead of being refused as JSON.
     */
    private JsonNode singleJsonValue(String text) {
        char first = firstChar(text);
        if (first != '{' && first != '[') {
            return null;
        }
        try (JsonParser parser = mapper.getFactory().createParser(text)) {
            JsonNode root = mapper.readTree(parser);
            // A second token means the body is a stream of values (JSONL), not one payload
            return parser.nextToken() == null ? root : null;
        } catch (IOException error) {
            // Not JSON at all - the JSONL, CSV and text readers get their turn
            return null;
        }
    }

    /**
     * Only array elements are indexed. The body may be the array itself or an object that
     * carries one (an API page, an export wrapper): the wrapper is never indexed, only its
     * elements are. A payload without an array contributes no records here, so the caller can
     * try the other readers before it is refused.
     */
    private List<Map<String, Object>> jsonDocs(JsonNode root, String arrayPath, List<String> warnings) {
        if (root == null) {
            return List.of();
        }
        JsonNode array;
        if (arrayPath != null && !arrayPath.isBlank()) {
            JsonNode picked = dig(root, arrayPath.trim());
            if (picked == null || !picked.isArray()) {
                throw new ApiException(400, "No array at \"" + arrayPath + "\" in the posted JSON");
            }
            array = picked;
            warnings.add("Indexed the array at \"" + arrayPath + "\" (" + array.size() + " elements)");
        } else {
            array = bestArray(root, 0);
            if (array == null) {
                return List.of();
            }
        }
        List<Map<String, Object>> docs = new ArrayList<>();
        collectElements(array, docs);
        if (docs.isEmpty()) {
            throw new ApiException(400, "The posted JSON array holds no elements to index");
        }
        return docs;
    }

    /** The array a payload's records live in: the one holding the most objects. */
    private JsonNode bestArray(JsonNode node, int depth) {
        if (node == null || depth > 3) {
            return null;
        }
        if (node.isArray()) {
            return node.size() == 0 ? null : node;
        }
        if (!node.isObject()) {
            return null;
        }
        JsonNode best = null;
        for (JsonNode child : node) {
            JsonNode candidate = bestArray(child, depth + 1);
            if (candidate != null && (best == null || weight(candidate) > weight(best))) {
                best = candidate;
            }
        }
        return best;
    }

    /** How much an array looks like the record list: object elements count twice. */
    private static int weight(JsonNode array) {
        int score = array.size();
        for (JsonNode item : array) {
            if (item.isObject()) {
                score++;
            }
        }
        return score;
    }

    /** Every element is one document; a nested array contributes its own elements. */
    private void collectElements(JsonNode array, List<Map<String, Object>> docs) {
        for (JsonNode node : array) {
            if (node == null || node.isNull()) {
                continue;
            }
            if (node.isArray()) {
                collectElements(node, docs);
            } else if (node.isObject()) {
                docs.add(asMap(node));
            } else {
                Map<String, Object> doc = new LinkedHashMap<>();
                doc.put("value", mapper.convertValue(node, Object.class));
                docs.add(doc);
            }
        }
    }

    /** Walks a dotted path through objects and array positions. */
    private JsonNode dig(JsonNode root, String path) {
        JsonNode current = root;
        for (String part : path.split("\\.")) {
            if (current == null) {
                return null;
            }
            if (current.isArray() && !part.isEmpty() && part.chars().allMatch(Character::isDigit)) {
                current = current.get(Integer.parseInt(part));
            } else {
                current = current.get(part);
            }
        }
        return current;
    }

    /**
     * Every line has to be JSON, otherwise this is not a JSONL file. A line that is an array (a
     * chunk of a dump, one batch per line) contributes its own elements, exactly as the same value
     * would inside one array body.
     */
    private List<Map<String, Object>> jsonlDocs(String text) {
        List<Map<String, Object>> docs = new ArrayList<>();
        for (String line : text.split("\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            JsonNode node;
            try {
                node = mapper.readTree(trimmed);
            } catch (IOException error) {
                return List.of();
            }
            if (node == null || node.isNull()) {
                return List.of();
            }
            if (node.isArray()) {
                collectElements(node, docs);
                continue;
            }
            if (!node.isObject()) {
                return List.of();
            }
            docs.add(asMap(node));
        }
        return docs;
    }

    /** A header row plus rows of the same width; quoted cells may span lines. */
    private List<Map<String, Object>> csvDocs(String text, List<String> warnings) {
        char delimiter = detectDelimiter(text);
        List<List<String>> rows = new ArrayList<>();
        List<Integer> rowLines = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        int line = 1;
        int rowLine = 1;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\r') {
                continue;
            }
            if (quoted) {
                if (ch == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (ch == '"') {
                    quoted = false;
                } else {
                    if (ch == '\n') {
                        line++;
                    }
                    cell.append(ch);
                }
                continue;
            }
            if (ch == '"') {
                quoted = true;
                continue;
            }
            if (ch == '\n') {
                row.add(cell.toString().trim());
                cell.setLength(0);
                if (!(row.size() == 1 && row.get(0).isEmpty())) {
                    rows.add(row);
                    rowLines.add(rowLine);
                }
                row = new ArrayList<>();
                line++;
                rowLine = line;
                continue;
            }
            if (ch == delimiter) {
                row.add(cell.toString().trim());
                cell.setLength(0);
                continue;
            }
            cell.append(ch);
        }
        row.add(cell.toString().trim());
        if (!(row.size() == 1 && row.get(0).isEmpty())) {
            rows.add(row);
            rowLines.add(rowLine);
        }
        if (rows.size() < 2) {
            return List.of();
        }
        List<String> headers = rows.get(0);
        if (headers.size() < 2) {
            return List.of();
        }
        List<Map<String, Object>> docs = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            List<String> cells = rows.get(r);
            if (cells.size() != headers.size()) {
                warnings.add("CSV line " + rowLines.get(r) + " skipped: " + cells.size()
                        + " cells but the header has " + headers.size());
                continue;
            }
            Map<String, Object> doc = new LinkedHashMap<>();
            for (int c = 0; c < headers.size(); c++) {
                String name = headers.get(c).isBlank() ? "column_" + (c + 1) : headers.get(c);
                doc.put(name, typed(cells.get(c)));
            }
            docs.add(doc);
        }
        return docs;
    }

    /** Tab, semicolon or comma, decided from the header line. */
    private char detectDelimiter(String text) {
        int end = text.indexOf('\n');
        String header = end < 0 ? text : text.substring(0, end);
        if (header.indexOf('\t') >= 0) {
            return '\t';
        }
        return header.indexOf(';') >= 0 ? ';' : ',';
    }

    /** One CSV cell typed: empty stays text, a whole number becomes a long, a decimal a double. */
    private Object typed(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException ignored) {
            // not a whole number - the decimal and boolean cases follow
        }
        try {
            return Double.parseDouble(trimmed);
        } catch (NumberFormatException ignored) {
            // not a number either
        }
        if ("true".equalsIgnoreCase(trimmed) || "false".equalsIgnoreCase(trimmed)) {
            return Boolean.parseBoolean(trimmed);
        }
        return trimmed;
    }

    /** Blocks are separated by a blank line; lines and file are the other two ways to split. */
    private List<Map<String, Object>> textDocs(String filename, String text, String mode) {
        String clean = text.replace("\r\n", "\n");
        String[] parts;
        if ("file".equals(mode)) {
            parts = new String[]{clean};
        } else if ("lines".equals(mode)) {
            parts = clean.split("\\n");
        } else {
            parts = clean.split("\\n\\s*\\n");
        }
        List<Map<String, Object>> docs = new ArrayList<>();
        for (int i = 0; i < parts.length; i++) {
            String content = parts[i].trim();
            if (content.isEmpty()) {
                continue;
            }
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("file", filename == null ? "" : filename);
            doc.put("chunk", i);
            doc.put("content", content);
            docs.add(doc);
        }
        return docs;
    }

    /** Comma-separated field patterns; a trailing star matches a prefix. */
    private List<String> patterns(String value) {
        List<String> out = new ArrayList<>();
        if (value == null) {
            return out;
        }
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    /** One record shaped: include keeps only the named fields, exclude then drops its own. */
    private Map<String, Object> select(Map<String, Object> doc, List<String> include, List<String> exclude) {
        Map<String, Object> kept = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : doc.entrySet()) {
            String name = entry.getKey();
            if ("_id".equals(name)) {
                kept.put(name, entry.getValue());
                continue;
            }
            boolean wanted = include.isEmpty() || matches(include, name);
            if (wanted && !matches(exclude, name)) {
                kept.put(name, entry.getValue());
            }
        }
        return kept;
    }

    /** True when a field name matches one pattern: an exact name, or a prefix when it ends in *. */
    private boolean matches(List<String> patterns, String name) {
        for (String pattern : patterns) {
            if (pattern.endsWith("*")) {
                if (name.startsWith(pattern.substring(0, pattern.length() - 1))) {
                    return true;
                }
            } else if (pattern.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /** Nested objects become dotted field names, so every leaf can carry its own mapping. */
    private Map<String, Object> flat(Map<String, Object> doc, String prefix) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : doc.entrySet()) {
            String key = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> nested) {
                Map<String, Object> child = new LinkedHashMap<>();
                for (Map.Entry<?, ?> inner : nested.entrySet()) {
                    child.put(String.valueOf(inner.getKey()), inner.getValue());
                }
                out.putAll(flat(child, key));
            } else {
                out.put(key, value);
            }
        }
        return out;
    }

    /** Reads a dotted path out of a record, so the id may sit inside a nested object. */
    private Object value(Map<String, Object> doc, String path) {
        Object current = doc;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
        }
        return current;
    }

    /** One JSON object node as a mutable map, which is what the mapper reads records into. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(JsonNode node) {
        return mapper.convertValue(node, Map.class);
    }
}
