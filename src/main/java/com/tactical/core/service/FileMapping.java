package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Infers an Elasticsearch mapping from the records, then applies whatever the caller overrode.
 * The inference is shaped for analytical queries: a short string becomes keyword, prose becomes
 * text with a keyword subfield so it can still be filtered and aggregated exactly, and the
 * mapping opens with the fields an analytical query touches most.
 */
public final class FileMapping {

    private static final Pattern DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}([T ].*)?$");
    /** Longer than this, a value is prose: text with a keyword subfield, never a bare keyword. */
    private static final int MAX_KEYWORD = 120;
    /** Names a query filters or groups by, so those fields open the mapping. */
    private static final Pattern IDENTITY = Pattern.compile("(?i)^(id|.*[._]id|uuid|guid|key|code|sku"
            + "|isbn|slug|type|kind|category|categories|tag|tags|status|state|group|label|name|author"
            + "|source|lang|language)$");

    private final ObjectMapper mapper;

    /** Binds the JSON reader used for the overrides. */
    public FileMapping(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * One property per field, typed from the values the records actually carry and ordered the way
     * an analytical query reads a mapping: identity and category fields first, then dates, then
     * numbers, then the exact-value fields, then prose; the most present field leads its group.
     */
    public Map<String, Object> properties(List<Map<String, Object>> docs, List<String> warnings) {
        Map<String, Counts> fields = new LinkedHashMap<>();
        int sample = Math.min(docs.size(), 400);
        for (int i = 0; i < sample; i++) {
            for (Map.Entry<String, Object> entry : docs.get(i).entrySet()) {
                if ("_id".equals(entry.getKey())) {
                    continue;
                }
                fields.computeIfAbsent(entry.getKey(), key -> new Counts()).add(entry.getValue());
            }
        }
        List<Planned> planned = new ArrayList<>();
        for (Map.Entry<String, Counts> entry : fields.entrySet()) {
            Counts c = entry.getValue();
            int total = c.total();
            if (total == 0) {
                warnings.add("Field \"" + entry.getKey() + "\" is empty in every record and was left out");
                continue;
            }
            Map<String, Object> definition = new LinkedHashMap<>();
            if (c.dates == total) {
                definition.put("type", "date");
            } else if (c.bools == total) {
                definition.put("type", "boolean");
            } else if (c.numbers == total) {
                definition.put("type", c.ints == total ? "long" : "double");
            } else if (c.objects == total) {
                definition.put("type", "object");
                definition.put("enabled", false);
            } else if (c.arrays == total) {
                definition.put("type", "keyword");
            } else if (c.strings == total) {
                // A short value is an exact value: keyword, so a filter and an aggregation both
                // work on it. Only real prose keeps the analyser, and it keeps a keyword subfield.
                boolean prose = c.maxLen > MAX_KEYWORD;
                if (prose) {
                    definition.putAll(textWithKeyword());
                } else {
                    definition.put("type", "keyword");
                }
            } else {
                definition.putAll(textWithKeyword());
                warnings.add("Field \"" + entry.getKey() + "\" holds more than one type and was mapped as text");
            }
            if (total < sample) {
                warnings.add("Field \"" + entry.getKey() + "\" appears in " + total + " of " + sample + " sampled records");
            }
            planned.add(new Planned(entry.getKey(), definition, rank(entry.getKey(), definition), total));
        }
        planned.sort(Comparator.comparingInt(Planned::rank)
                .thenComparing(Comparator.comparingInt(Planned::total).reversed())
                .thenComparing(Planned::name));
        Map<String, Object> properties = new LinkedHashMap<>();
        for (Planned field : planned) {
            properties.put(field.name(), field.definition());
        }
        return properties;
    }

    /** A text field that keeps a keyword subfield, so exact match and aggregation still work. */
    private static Map<String, Object> textWithKeyword() {
        // Both maps are ordered: an unordered one writes type and ignore_above in whatever order
        // the JVM happens to iterate, and a mapping whose keys move is a mapping nobody can match
        Map<String, Object> keyword = new LinkedHashMap<>();
        keyword.put("type", "keyword");
        keyword.put("ignore_above", 256);
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("type", "text");
        definition.put("fields", Map.of("keyword", keyword));
        return definition;
    }

    /**
     * Where a field belongs in the mapping: identity and category fields first, then dates, then
     * numbers, then the exact-value fields, then prose. A mapping read top to bottom then starts
     * with the fields a data-science query filters and groups by.
     */
    private static int rank(String name, Map<String, Object> definition) {
        String type = String.valueOf(definition.get("type"));
        if (IDENTITY.matcher(name).matches()) {
            return 0;
        }
        if ("date".equals(type)) {
            return 1;
        }
        if ("long".equals(type) || "double".equals(type)) {
            return 2;
        }
        if ("keyword".equals(type) || "boolean".equals(type)) {
            return 3;
        }
        return 4;
    }

    /**
     * The field definitions the caller sent. The parameter may be a bare field map or an object
     * with a properties block; a definition is a type name or a full definition object.
     */
    public Map<String, Object> overrideProperties(String json, List<String> warnings) {
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode node = parse(json);
        if (node == null) {
            return out;
        }
        JsonNode fields = node.path("properties").isObject() ? node.path("properties") : node;
        if (!fields.isObject()) {
            throw new ApiException(400, "The mapping parameter must be an object of field definitions");
        }
        Iterator<Map.Entry<String, JsonNode>> it = fields.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> entry = it.next();
            JsonNode definition = entry.getValue();
            if (definition.isTextual()) {
                out.put(entry.getKey(), Map.of("type", definition.asText()));
            } else if (definition.isObject()) {
                out.put(entry.getKey(), asMap(definition));
            } else {
                throw new ApiException(400, "Field \"" + entry.getKey() + "\" needs a type name or a definition object");
            }
        }
        if (!out.isEmpty()) {
            warnings.add("Mapping overrides sent for " + String.join(", ", out.keySet()));
        }
        return out;
    }

    /** The index settings the caller sent, if any. */
    public Map<String, Object> overrideSettings(String json) {
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode node = parse(json);
        if (node == null) {
            return out;
        }
        JsonNode settings = node.path("settings");
        if (settings.isObject()) {
            out.putAll(asMap(settings));
        }
        return out;
    }

    /** The mapping the caller sent as JSON, or null when the parameter was left out. */
    private JsonNode parse(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(json);
        } catch (IOException error) {
            throw new ApiException(400, "The mapping parameter is not valid JSON: " + error.getMessage());
        }
    }

    /** One JSON object node as a mutable map, which is what the inference reads values from. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(JsonNode node) {
        return mapper.convertValue(node, Map.class);
    }

    /** One inferred field with the keys it is ordered by. */
    private record Planned(String name, Map<String, Object> definition, int rank, int total) {
    }

    /** Value tally for one field; a field whose values disagree falls back to text. */
    private static final class Counts {

        int numbers;
        int ints;
        int bools;
        int dates;
        int strings;
        int arrays;
        int objects;
        int maxLen;

        int total() {
            return numbers + bools + dates + strings + arrays + objects;
        }

        void add(Object value) {
            if (value == null) {
                return;
            }
            if (value instanceof Boolean) {
                bools++;
                return;
            }
            if (value instanceof Number number) {
                numbers++;
                if (number.doubleValue() == Math.rint(number.doubleValue())) {
                    ints++;
                }
                return;
            }
            if (value instanceof String string) {
                strings++;
                maxLen = Math.max(maxLen, string.length());
                if (DATE.matcher(string.trim()).matches()) {
                    dates++;
                }
                return;
            }
            if (value instanceof List<?> list) {
                arrays++;
                for (Object item : list) {
                    if (item instanceof String string) {
                        strings++;
                        maxLen = Math.max(maxLen, string.length());
                    } else if (item instanceof Map) {
                        objects++;
                    }
                }
                return;
            }
            if (value instanceof Map) {
                objects++;
            }
        }
    }
}
