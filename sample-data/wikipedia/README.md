# Wikipedia sample data

Wikipedia exports live here, one chunk per file. The script posts every source file of this folder
into one index, in name order, each appended after the last; json, ndjson, csv and text are read,
and only this note and archives are skipped.

    scripts/import-wikipedia.sh                              # http://localhost:8080, index articles
    scripts/import-wikipedia.sh http://host:8080 my_index

    curl -s -X POST "http://localhost:8080/api/ingest/file?index=articles&idField=identifier&append=true" \
      -F "file=@sample-data/wikipedia/part-1.json"

Only array elements are indexed, and a record that carries its article in a content element is
stored as that element's fields. Add embed to write a vector per record:

    curl -s -X POST "http://localhost:8080/api/ingest/file?index=articles&idField=identifier&append=true&embed=title,text" \
      -F "file=@sample-data/wikipedia/part-1.json"

scripts/import-samples.sh does not read this folder: a Wikipedia export is large, so it is imported
when it is wanted rather than on every start.
