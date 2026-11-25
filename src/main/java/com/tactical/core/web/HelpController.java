package com.tactical.core.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Prints every call the scripts make as one copy-paste curl sheet. The host is read from the
 * request, so a sheet taken from a remote instance addresses that instance, and the core and
 * query names can be overridden, so the same sheet describes your own core.
 */
@RestController
public class HelpController {

    /**
     * GET /api/help - the whole scripted sequence, one complete command per line. Copy a line,
     * copy a block, or copy the sheet as a whole: it is a runnable shell script as it stands.
     */
    @GetMapping(value = "/api/help", produces = MediaType.TEXT_PLAIN_VALUE)
    public String help(@RequestParam(defaultValue = "verify") String core,
                       @RequestParam(defaultValue = "ocean") String query,
                       HttpServletRequest request) {
        String base = ServletUriComponentsBuilder.fromRequestUri(request)
                .replacePath(null)
                .replaceQuery(null)
                .build()
                .toUriString();
        String coreIndex = "knowledge_core_" + core;
        String sheet = """
                # tactical-core - every endpoint the scripts call, as one copy-paste curl command each
                #
                # base   {base}
                # core   {core}   (index {coreIndex})
                # query  {query}
                #
                # Every command is complete on its own line: copy one line, paste it, run it. The
                # order is the order scripts/verify.sh and scripts/test.sh use, so the whole sheet
                # also runs top to bottom as a shell script. {id} is the job id printed by the
                # submit above it. The RAG block lifts the hits array with jq; without jq, paste
                # the hits into the body by hand. Only the last line is destructive.

                # 1  installation - the service and both dependencies
                curl -s {base}/api/health
                curl -s {base}/api/models

                # 2  personas - import the export, list it, read one, define one inline, remove it
                curl -s -X POST {base}/api/personas/import -H 'Content-Type: application/json' -d '{"path":"classpath:sample-data/personas-export.json"}'
                curl -s {base}/api/personas
                curl -s {base}/api/personas/magician
                curl -s -X POST {base}/api/personas -H 'Content-Type: application/json' -d '{"name":"Reviewer","instructions":"List the three weakest points of the proposal.","tone":"Blunt"}'
                curl -s {base}/api/personas/reviewer
                curl -s -X DELETE {base}/api/personas/reviewer

                # 3  chat - complete and streamed, each with and without a persona
                curl -s -X POST {base}/api/chat -H 'Content-Type: application/json' -d '{"prompt":"Reply with the single word: ready"}'
                curl -s -X POST {base}/api/chat -H 'Content-Type: application/json' -d '{"prompt":"Reply with the single word: ready","persona":"magician"}'
                curl -sN -X POST {base}/api/chat/stream -H 'Content-Type: application/json' -d '{"prompt":"Say hello in one short sentence."}'
                curl -sN -X POST {base}/api/chat/stream -H 'Content-Type: application/json' -d '{"prompt":"Say hello in one short sentence.","persona":"angel"}'

                # 4  cores - the list the UI shows, empty on a fresh install
                curl -s {base}/api/cores

                # 5  ingest - the shipped samples first, then one core built from the query
                curl -s -X POST {base}/api/samples/import -H 'Content-Type: application/json' -d '{}'
                curl -s -X POST {base}/api/samples/import-quotes -H 'Content-Type: application/json' -d '{}'
                curl -s -X POST {base}/api/ingest -H 'Content-Type: application/json' -d '{"queries":["{query}"],"coreName":"{core}","embed":true}'
                curl -s {base}/api/cores/{core}/mapping
                curl -s -X POST {base}/api/cores/{core}/mapping

                # 6  search - BM25, kNN and hybrid on one body, then the two tag pipelines
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"text","k":5}'
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"knn","k":5}'
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"hybrid","k":5}'
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"tags":["{query}"],"k":5,"cores":["{coreIndex}"]}'
                curl -s -X POST {base}/api/search/tags -H 'Content-Type: application/json' -d '{"cores":["{coreIndex}"]}'

                # 7  insight - what the hits say, and the keywords they never carried (one completion each)
                curl -s -X POST {base}/api/search/summary -H 'Content-Type: application/json' -d '{"query":"{query}","hits":[]}'
                curl -s -X POST {base}/api/search/keywords -H 'Content-Type: application/json' -d '{"query":"{query}","hits":[]}'

                # 8  RAG synthesis - the hybrid hits resolved back to their originals
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"hybrid","k":5}' > /tmp/hits.json
                jq -c '{query:"{query}", hits:.hits}' /tmp/hits.json > /tmp/rag.json
                curl -s -X POST {base}/api/rag/synthesize -H 'Content-Type: application/json' -d @/tmp/rag.json

                # 9  ingest job - submitted as 202, listed, read by id, then cancelled
                curl -s -X POST {base}/api/ingest/jobs -H 'Content-Type: application/json' -d '{"queries":["{query}"],"coreName":"{core}","embed":true}'
                curl -s {base}/api/ingest/jobs
                curl -s {base}/api/ingest/jobs/{id}
                curl -s -X DELETE {base}/api/ingest/jobs/{id}

                # 10 export and reporting - both formats, then the installation at a glance
                curl -s "{base}/api/export/cores/{core}?format=ndjson&limit=5"
                curl -s "{base}/api/export/cores/{core}?format=csv&limit=5"
                curl -s {base}/api/reports/overview

                # 11 one RAG turn - search, resolve and answer in a single call, as a persona
                curl -s -X POST {base}/api/rag/chat -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"hybrid","k":5,"cores":["{coreIndex}"],"persona":"magician"}'

                # 12 text transforms - correction, translation, improvement and variation
                curl -s {base}/api/text/modes
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"their going too the market tommorow","mode":"correct"}'
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"The report is ready.","mode":"translate","target":"German"}'
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"The report is ready.","mode":"variation","count":3,"tone":"formal"}'

                # 13 prompt enhancement - one rough prompt rewritten, with what was added
                curl -s {base}/api/prompt/styles
                curl -s -X POST {base}/api/prompt/enhance -H 'Content-Type: application/json' -d '{"prompt":"write about our new pricing","style":"detailed","audience":"the sales team"}'

                # 14 persona routing - the persona id that should answer, and the answer it gave
                curl -s -X POST {base}/api/personas/route -H 'Content-Type: application/json' -d '{"prompt":"what are the risks of shipping on friday?"}'

                # 15 pipelines - the seeded definitions, the components, one run, then create, add, run, delete
                curl -s {base}/api/pipeline
                curl -s {base}/api/pipeline/components
                curl -s {base}/api/pipeline/hybrid-cited-answer
                curl -s -X POST {base}/api/pipeline/hybrid-cited-answer/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                curl -s -X POST {base}/api/pipeline -H 'Content-Type: application/json' -d '{"name":"Help pipeline","steps":[{"id":"s1","type":"search","mode":"hybrid","k":5}]}'
                curl -s -X POST {base}/api/pipeline/help-pipeline/steps -H 'Content-Type: application/json' -d '{"component":"llm.brief"}'
                curl -s -X POST {base}/api/pipeline/help-pipeline/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                curl -s -X DELETE {base}/api/pipeline/help-pipeline

                # 16 url ingest - a file that already lives at an address, streamed in and indexed
                curl -sN -X POST "{base}/api/ingest/http?url={base}/api/pipeline&dryRun=true&idField=id"
                curl -s -X POST "{base}/api/ingest/http?url={base}/api/pipeline&index=help_http&idField=id&stream=false"
                curl -s "{base}/api/ingest/log?limit=5"

                # 17 s3 ingest - the tenant profiles, one prefix, one key, then a profile defined and removed
                curl -s {base}/api/ingest/s3/profiles
                curl -sN -X POST "{base}/api/ingest/s3?prefix=exports/"
                curl -s -X POST "{base}/api/ingest/s3?stream=false&keys=exports/orders.json&idField=id"
                curl -s -X POST "{base}/api/ingest/s3/profiles" -H 'Content-Type: application/json' -d '{"id":"acme","tenant":"acme","endpoint":"http://localhost:9000","region":"us-east-1","bucket":"acme-docs","accessKey":"minioadmin","secretKey":"minioadmin","pathStyle":true}'
                curl -s -X POST "{base}/api/ingest/s3?stream=false&profile=acme&limit=5"
                curl -s -X DELETE "{base}/api/ingest/s3/profiles/acme"

                # 18 cleanup - destructive: drops the core and every document in it
                curl -s -X DELETE {base}/api/cores/{coreIndex}
                """;
        return sheet.replace("{base}", base)
                .replace("{coreIndex}", coreIndex)
                .replace("{core}", core)
                .replace("{query}", query);
    }
}
