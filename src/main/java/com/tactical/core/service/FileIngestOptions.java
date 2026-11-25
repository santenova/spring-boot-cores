package com.tactical.core.service;

import java.util.ArrayList;
import java.util.List;

/**
 * One file ingest request: which records to read, how to shape them and where they land.
 * Every value is optional; the service fills in the defaults.
 *
 * @param index    explicit index name, or null for knowledge_file_&lt;stem&gt;_&lt;stamp&gt;
 * @param mode     auto, blocks, lines or file
 * @param array    dotted path of the array to index, or null to pick the best one
 * @param include  comma-separated fields to keep (a trailing * matches a prefix)
 * @param exclude  comma-separated fields to drop
 * @param flatten  turn nested objects into dotted field names
 * @param idField  field whose value becomes the document id
 * @param idMode   replace (default) or create, which rejects an existing id
 * @param mapping  JSON with field definitions and/or index settings
 * @param recreate delete an existing index of the same name first
 * @param append   add to an existing index instead of replacing it: its documents are kept and
 *                 its mapping is extended with any field the file brings; recreate is ignored then
 * @param dryRun   stop after the mapping and report what would happen
 * @param vector   embed (or any value but none/false) stores a dense vector per record
 * @param source   comma-separated fields the embedded text is read from; empty means the whole record
 * @param embed    comma-separated fields to embed: the shorthand for vector=embed with those fields
 *                 as the source, so embed=name,summary needs no source of its own
 * @param densevector the field the vector is stored in; embedding when it is not named
 */
public record FileIngestOptions(String index, String mode, String array, String include, String exclude,
                                boolean flatten, String idField, String idMode, String mapping,
                                boolean recreate, boolean append, boolean dryRun, String vector, String source,
                                String embed, String densevector) {

    /** The field a vector is stored in when densevector names none. */
    public static final String DEFAULT_VECTOR_FIELD = "embedding";

    /**
     * Folds the shorthand into the two fields it stands for, so every caller - both endpoints and
     * the set importer that copies the options - sees one normalized request. embed=name,summary
     * becomes vector=embed with source=name,summary; an explicit vector or source still wins.
     */
    public FileIngestOptions {
        if ((vector == null || vector.isBlank()) && embed != null && !embed.isBlank()) {
            vector = "embed";
            if (source == null || source.isBlank()) {
                source = embed;
            }
        }
    }

    /** The field the vector is stored in: densevector when it was named, embedding otherwise. */
    public String vectorField() {
        return densevector == null || densevector.isBlank() ? DEFAULT_VECTOR_FIELD : densevector.trim();
    }

    /** True when the caller asked for a dense vector per record (vector=embed or embed=fields). */
    public boolean embedding() {
        String mode = vector == null ? "" : vector.trim();
        return !mode.isEmpty() && !"none".equalsIgnoreCase(mode) && !"false".equalsIgnoreCase(mode);
    }

    /** The fields the embedded text is read from; an empty list means the whole record. */
    public List<String> sources() {
        List<String> out = new ArrayList<>();
        if (source == null) {
            return out;
        }
        for (String part : source.split(",")) {
            String field = part.trim();
            if (!field.isEmpty()) {
                out.add(field);
            }
        }
        return out;
    }
}
