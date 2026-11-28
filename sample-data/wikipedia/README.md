# Wikipedia sample data

Wikipedia exports for this project live here, one chunk per file. scripts/import-wikipedia.sh posts
every source file of this folder into one index, in name order, appending each file after the last,
so a dump split into many parts becomes a single searchable core. Nothing has to be named a certain
way: json, ndjson, csv and plain text are all read, and only this note and archives are skipped:

    scripts/import-wikipedia.sh                              # http://localhost:8080, index articles
    scripts/import-wikipedia.sh http://host:8080 my_index    # a named host and index

One file on its own is the same call the script makes:

    curl -s -X POST "http://localhost:8080/api/ingest/file?index=articles&idField=identifier&append=true" \
      -F "file=@sample-data/wikipedia/part-1.json"

Only array elements are indexed, and a record that carries its article in a content element is
stored as that element's fields rather than as the wrapper around it, so a chunk lands as one
document per article however deeply it was wrapped.

The importer reads NDJSON and CSV as records, infers the mapping, and writes one dense vector per
record when the embed option names the fields it is built from:

    curl -s -X POST "http://localhost:8080/api/ingest/file?index=articles&idField=identifier&append=true&embed=title,text" \
      -F "file=@sample-data/wikipedia/part-1.json"

Nothing in this folder is loaded by scripts/import-samples.sh: a Wikipedia export is large, so it
is imported when it is wanted rather than on every start.
