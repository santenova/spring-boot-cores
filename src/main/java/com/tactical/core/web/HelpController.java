package com.tactical.core.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * Every call the scripts make, as one JSON document: twenty-one numbered blocks, each with the calls
 * it makes in the order scripts/verify.sh and scripts/test.sh run them. The host is read from the
 * request, so a document taken from a remote instance addresses that instance, and the core and
 * the query can be overridden, so the same document describes your own core and your own topic.
 * The sheet below stays the single source: the JSON is read out of it, and format=text answers the
 * sheet unchanged, one complete command per line, so it still runs as a shell script.
 */
@RestController
public class HelpController {

    /**
     * GET /api/help - the whole scripted sequence as JSON: the host it was asked from, the three
     * names, and every block with its calls. Each call carries its command, and the verb and the
     * path when it is a curl call. Add format=text for the plain sheet:
     * curl -s http://localhost:8080/api/help | jq '.blocks[] | .title'
     * curl -s "http://localhost:8080/api/help?format=text" | bash
     */
    @GetMapping("/api/help")
    public ResponseEntity<String> help(@RequestParam(defaultValue = "verify") String core,
                                       @RequestParam(defaultValue = "microplastics in marine food webs and marine conservation") String query,
                                       @RequestParam(defaultValue = "json") String format,
                                       HttpServletRequest request) {
        String base = ServletUriComponentsBuilder.fromRequestUri(request)
                .replacePath(null)
                .replaceQuery(null)
                .build()
                .toUriString();
        String coreIndex = "knowledge_core_" + core;
        String sheet = """
                # tactical-core - every call the scripts make, one copy-paste curl command each
                #
                # This is the text sheet: GET /api/help answers the same sequence as JSON by
                # default, with ?format=text for this. The JSON carries every block below, and
                # each call with its command, its verb and its path.
                #
                # base   {base}
                # core   {core}   (index {coreIndex})
                # query  {query}
                #
                # Twenty-one numbered blocks, in the order scripts/verify.sh and scripts/test.sh run
                # them, with the session flow, the tool registry and the queue after them, so the
                # sheet also runs top to bottom as a script:
                #   bash <(curl -s {base}/api/help?format=text)
                #
                #   1 installation         8 RAG synthesis        15 pipelines: every one, one run each
                #   2 personas             9 ingest jobs          16 url ingest
                #   3 chat                10 export and report    17 s3 ingest
                #   4 cores               11 one RAG turn         18 sessions
                #   5 ingest              12 text transforms      19 tools
                #   6 search              13 prompt enhancement   20 queue
                #   7 insight             14 routing and solution 21 cleanup (destructive)
                #
                # Every line is complete on its own: copy one line, paste it, run it. {id} is the
                # job id printed by the submit above it, and $KEY in block 18 is the session key
                # the login sets. The RAG block lifts the hits array with jq; without jq, paste the
                # hits into the body by hand. Only block 21 destroys anything a block before it
                # produced.
                #
                # What success looks like: health names both dependencies true, the persona
                # registry lists the import, every search block answers hits, each pipeline run
                # answers one result per step with ok true, and the overview counts the core.

                # 1  installation - the service up, the models the host serves, and the LLM endpoint index
                curl -s {base}/api/health
                curl -s {base}/api/models
                curl -s {base}/api/llm/endpoints
                curl -s {base}/api/llm/usage
                curl -s -X POST {base}/api/llm/endpoints/ollama/activate
                curl -s -X POST {base}/api/llm/embeddings/benchmark -H 'Content-Type: application/json' -d '{"runs":1}'

                # 2  personas - import the export, then define the Marine Biologist the blocks below
                #    name; the id is the slug of its name, and a Reviewer is defined and removed again
                curl -s -X POST {base}/api/personas/import -H 'Content-Type: application/json' -d '{"path":"classpath:sample-data/personas-export.json"}'
                curl -s {base}/api/personas
                curl -s -X POST {base}/api/personas -H 'Content-Type: application/json' -d '{"name":"Marine Biologist","instructions":"You are a marine biologist. Answer from field evidence, name the species and the depth range, and keep it to three short paragraphs.","tone":"Precise","category":"science","expertise_areas":["Marine Biology","Marine ecosystems and their conservation"]}'
                curl -s {base}/api/personas/marine-biologist
                curl -s -X POST {base}/api/personas -H 'Content-Type: application/json' -d '{"name":"Reviewer","instructions":"List the three weakest points of the microplastic monitoring plan.","tone":"Blunt"}'
                curl -s {base}/api/personas/reviewer
                curl -s -X DELETE {base}/api/personas/reviewer

                # 3  chat - complete and streamed, each with and without a persona; then a conversation
                curl -s -X POST {base}/api/chat -H 'Content-Type: application/json' -d '{"prompt":"Name one species that ingests microplastics, in one word."}'
                curl -s -X POST {base}/api/chat -H 'Content-Type: application/json' -d '{"prompt":"Name one species that ingests microplastics, in one word.","persona":"marine-biologist"}'
                curl -sN -X POST {base}/api/chat/stream -H 'Content-Type: application/json' -d '{"prompt":"Summarise in one sentence how microplastics enter the marine food web."}'
                curl -sN -X POST {base}/api/chat/stream -H 'Content-Type: application/json' -d '{"prompt":"Summarise in one sentence how microplastics enter the marine food web.","persona":"marine-biologist"}'
                CONV=$(curl -s -X POST {base}/api/chat/conversation -H 'Content-Type: application/json' -d '{"metadata":{"topic":"{query}"},"messages":[{"role":"user","content":"{query}"}]}' | grep -o '"id":"conv_[^"]*"' | cut -d'"' -f4)
                curl -s {base}/api/chat/conversation/$CONV
                curl -s -X POST {base}/api/chat/conversation/$CONV -H 'Content-Type: application/json' -d '{"metadata":{"owner":"ops"}}'
                curl -s "{base}/api/chat/conversation?limit=20"
                curl -s -X DELETE {base}/api/chat/conversation/$CONV

                # 4  cores - the list the UI shows, empty on a fresh install
                curl -s {base}/api/cores

                # 5  ingest - the shipped samples first, then one core built from the query
                curl -s -X POST {base}/api/samples/import -H 'Content-Type: application/json' -d '{}'
                curl -s -X POST {base}/api/samples/import-quotes -H 'Content-Type: application/json' -d '{}'
                curl -s -X POST {base}/api/ingest -H 'Content-Type: application/json' -d '{"queries":["{query}"],"coreName":"{core}","embed":false}'
                #    the same ingest with the relevance pass on: every expanded term is searched on its
                #    own, the matches are merged and scored against the query as it was asked, and only
                #    what clears the threshold is tagged and indexed
                curl -s -X POST {base}/api/ingest -H 'Content-Type: application/json' -d '{"queries":["{query}"],"coreName":"{core}","embed":false,"resultLimit":20,"relevanceCheck":true,"relevanceThreshold":0.4}'
                curl -s {base}/api/cores/{core}/mapping
                curl -s -X POST {base}/api/cores/{core}/mapping

                # 6  search - BM25, kNN and hybrid on one body, then the two tag pipelines
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"text","k":5}'
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"knn","k":5}'
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"hybrid","k":5}'
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"tags":["{query}"],"k":5,"cores":["{coreIndex}"]}'
                curl -s -X POST {base}/api/search/tags -H 'Content-Type: application/json' -d '{"cores":["{coreIndex}"]}'

                # 7  insight - what the hits say, the keywords to try next, the questions they leave open and the evidence they lack (one completion each), then the inventory of what was retrieved (no model call)
                curl -s -X POST {base}/api/search/summary -H 'Content-Type: application/json' -d '{"query":"{query}","hits":[]}'
                curl -s -X POST {base}/api/search/keywords -H 'Content-Type: application/json' -d '{"query":"{query}","hits":[]}'
                curl -s -X POST {base}/api/search/questions -H 'Content-Type: application/json' -d '{"query":"{query}","hits":[]}'
                curl -s -X POST {base}/api/search/gaps -H 'Content-Type: application/json' -d '{"query":"{query}","hits":[]}'
                curl -s -X POST {base}/api/search/inventory -H 'Content-Type: application/json' -d '{"query":"{query}","hits":[]}'

                # 8  RAG synthesis - the hybrid hits resolved back to their originals
                curl -s -X POST {base}/api/search -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"hybrid","k":5}' > /tmp/hits.json
                jq -c '{query:"{query}", hits:.hits}' /tmp/hits.json > /tmp/rag.json
                curl -s -X POST {base}/api/rag/synthesize -H 'Content-Type: application/json' -d @/tmp/rag.json

                # 9  ingest job - submitted as 202, listed, read by id, then cancelled
                curl -s -X POST {base}/api/ingest/jobs -H 'Content-Type: application/json' -d '{"queries":["{query}"],"coreName":"{core}","embed":false}'
                curl -s {base}/api/ingest/jobs
                curl -s {base}/api/ingest/jobs/{id}
                curl -s -X DELETE {base}/api/ingest/jobs/{id}

                # 10 export and reporting - both formats, then the installation at a glance
                curl -s "{base}/api/export/cores/{core}?format=ndjson&limit=5"
                curl -s "{base}/api/export/cores/{core}?format=csv&limit=5"
                curl -s {base}/api/reports/overview

                # 11 one RAG turn - search, resolve and answer in a single call, as a persona
                curl -s -X POST {base}/api/rag/chat -H 'Content-Type: application/json' -d '{"query":"{query}","mode":"hybrid","k":5,"cores":["{coreIndex}"],"persona":"marine-biologist"}'

                # 12 text transforms - four modes, and the named pass inside each
                curl -s {base}/api/text/modes
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"their going too survey the reef tommorow","mode":"correct"}'
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"The microplastic survey covers twelve beaches in the marine protected area.","mode":"translate","target":"German"}'
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"Microplastic concentrations are highest inside the marine protected area.","mode":"variation","count":3,"tone":"formal"}'
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"The survey relies on manpower to cover the reef.","mode":"correct","focus":"bias"}'
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"Our survey covers twelve beaches.","mode":"improve","focus":"seo","keywords":"microplastics, marine conservation"}'
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"Microplastics are in every sample we took.","mode":"variation","focus":"hooks","count":4}'

                # 13 prompt enhancement - one rough prompt rewritten, with what was added
                curl -s {base}/api/prompt/styles
                curl -s -X POST {base}/api/prompt/enhance -H 'Content-Type: application/json' -d '{"prompt":"write about our microplastic monitoring programme","style":"detailed","audience":"the marine conservation board"}'
                curl -s -X POST {base}/api/prompt/expand -H 'Content-Type: application/json' -d '{"prompt":"microplastics in the North Sea","audience":"the marine conservation board"}'

                # 14 persona routing and solution - the persona that should answer, then a task
                #    sharpened, matched to its expertise areas and solved in that persona's voice.
                #    style is the enhancement (balanced, concise, detailed, technical, creative),
                #    never a translation: translating a text is block 12, mode translate plus target
                curl -s -X POST {base}/api/personas/route -H 'Content-Type: application/json' -d '{"prompt":"which marine species take up microplastics fastest?"}'
                curl -s -X POST {base}/api/solution -H 'Content-Type: application/json' -d '{"task":"{query}","style":"balanced","top":5}'
                curl -s -X POST {base}/api/solution -H 'Content-Type: application/json' -d '{"task":"our checkout conversion dropped 12% after the redesign","style":"detailed","top":5}'
                curl -s -X POST {base}/api/text/transform -H 'Content-Type: application/json' -d '{"text":"Our checkout conversion dropped 12% after the redesign.","mode":"translate","target":"German"}'

                # 15 pipelines - the stored definitions and the step catalog, then one run of each of
                # the seeded pipelines, then the lifecycle: create, add a component, run, delete
                curl -s {base}/api/pipeline
                curl -s {base}/api/pipeline/components
                # hybrid-cited-answer - hybrid search, then a cited answer: the shortest useful run
                curl -s -X POST {base}/api/pipeline/hybrid-cited-answer/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # bm25-brief - keyword search, then a written brief over the six hits
                curl -s -X POST {base}/api/pipeline/bm25-brief/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # semantic-keywords - vector search, then five terms to try next, as JSON
                curl -s -X POST {base}/api/pipeline/semantic-keywords/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # tag-drilldown - the query used as a tag path, then a cited answer from inside it
                curl -s -X POST {base}/api/pipeline/tag-drilldown/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # tag-landscape - tag counts and hits, then the themes and the gap they leave
                curl -s -X POST {base}/api/pipeline/tag-landscape/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # full-spectrum - BM25 then hybrid, then one cited answer over both
                curl -s -X POST {base}/api/pipeline/full-spectrum/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # tags-only - tag counts alone: no search, no model call, the cheapest smoke test
                curl -s -X POST {base}/api/pipeline/tags-only/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # retrieval-only - BM25 and kNN side by side, no completion
                curl -s -X POST {base}/api/pipeline/retrieval-only/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # wide-cited-answer - a 25 hit hybrid net, answered from the twelve best sources
                curl -s -X POST {base}/api/pipeline/wide-cited-answer/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # single-hit-brief - one kNN hit, three sentences: the smallest model call worth making
                curl -s -X POST {base}/api/pipeline/single-hit-brief/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # tag-scoped-answer - tag counts, tag scoped kNN, then a cited answer
                curl -s -X POST {base}/api/pipeline/tag-scoped-answer/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # comparison-table - where the sources agree and differ, as a JSON table
                curl -s -X POST {base}/api/pipeline/comparison-table/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # evidence-json - each claim with the hit number it came from, as JSON
                curl -s -X POST {base}/api/pipeline/evidence-json/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # executive-summary - three sentences of findings, then one next action
                curl -s -X POST {base}/api/pipeline/executive-summary/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # question-set - five questions these sources can already answer, as JSON
                curl -s -X POST {base}/api/pipeline/question-set/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # full-audit - BM25, kNN, hybrid and a cited answer in one four step run
                curl -s -X POST {base}/api/pipeline/full-audit/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # embedding-benchmark - every embedding model of the LLM endpoint index timed: the fastest first
                curl -s -X POST {base}/api/pipeline/embedding-benchmark/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # ollama-speed-test - the Ollama endpoints of the index pinged and scored against their real call times, with the model list each serves
                curl -s -X POST {base}/api/pipeline/ollama-speed-test/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # embed-then-ingest - the fastest embedding model activated, then two cores built from topics
                curl -s -X POST {base}/api/pipeline/embed-then-ingest/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # reranked-cited-answer - a 20 hit hybrid net, reordered on the query terms, answered from the best eight
                curl -s -X POST {base}/api/pipeline/reranked-cited-answer/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # reranked-brief - a 25 hit keyword net, reordered, then a brief over the six best
                curl -s -X POST {base}/api/pipeline/reranked-brief/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # rerank-only - one wide search and the reorder alone: no model call, no embedding
                curl -s -X POST {base}/api/pipeline/rerank-only/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # deep-audit - BM25, kNN, hybrid, the reranker, then a cited answer: five steps
                curl -s -X POST {base}/api/pipeline/deep-audit/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # enhanced-brief - the query sharpened into a brief, a hybrid search, then the answer
                curl -s -X POST {base}/api/pipeline/enhanced-brief/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # expertise-panel - the query sharpened, the expertise ranked, then a critique in that voice
                curl -s -X POST {base}/api/pipeline/expertise-panel/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # tag-questions - tag counts, a search inside the tag path, then five questions, as JSON
                curl -s -X POST {base}/api/pipeline/tag-questions/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # risk-register - every risk with a severity, its evidence and a mitigation, as JSON
                curl -s -X POST {base}/api/pipeline/risk-register/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # timeline-brief - the events the hits carry, as one timeline, oldest first
                curl -s -X POST {base}/api/pipeline/timeline-brief/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # gap-analysis - tag counts and hits, then what the corpus never covers
                curl -s -X POST {base}/api/pipeline/gap-analysis/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # reranked-digest - tag counts, a wide net, the reranker, then a one page digest
                curl -s -X POST {base}/api/pipeline/reranked-digest/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                # next-actions - a cited answer, then the five actions it implies, as JSON
                curl -s -X POST {base}/api/pipeline/next-actions/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                curl -s -X POST {base}/api/pipeline -H 'Content-Type: application/json' -d '{"name":"Help pipeline","steps":[{"id":"s1","type":"search","mode":"hybrid","k":5}]}'
                curl -s -X POST {base}/api/pipeline/help-pipeline/steps -H 'Content-Type: application/json' -d '{"component":"llm.brief"}'
                curl -s -X POST {base}/api/pipeline/help-pipeline/run -H 'Content-Type: application/json' -d '{"query":"{query}"}'
                curl -s -X DELETE {base}/api/pipeline/help-pipeline

                # 16 url ingest - a file that already lives at an address: one JSON answer, and the
                #    same import as SSE frames when stream=true asks for them
                curl -s -X POST "{base}/api/ingest/http?url={base}/api/pipeline&dryRun=true&idField=id"
                curl -s -X POST "{base}/api/ingest/http?url={base}/api/pipeline&index=help_http&idField=id"
                curl -sN -X POST "{base}/api/ingest/http?url={base}/api/pipeline&dryRun=true&stream=true"
                curl -s "{base}/api/ingest/log?limit=5"

                # 17 s3 ingest - the tenant profiles, one prefix, one key, then a profile defined and removed
                curl -s {base}/api/ingest/s3/profiles
                curl -s -X POST "{base}/api/ingest/s3?prefix=exports/"
                curl -sN -X POST "{base}/api/ingest/s3?prefix=exports/&stream=true"
                curl -s -X POST "{base}/api/ingest/s3?keys=exports/orders.json&idField=id"
                curl -s -X POST {base}/api/ingest/s3/profiles -H 'Content-Type: application/json' -d '{"id":"acme","tenant":"acme","endpoint":"http://localhost:9000","region":"us-east-1","bucket":"acme-docs","accessKey":"minioadmin","secretKey":"minioadmin","pathStyle":true}'
                curl -s -X POST "{base}/api/ingest/s3?profile=acme&limit=5"
                curl -s -X DELETE "{base}/api/ingest/s3/profiles/acme"

                # 18 sessions - the Keycloak login the gateway asks for: who is logged in, the key
                #    rotated, the trail read (administrators only), then the session ended. The
                #    development stack leaves the gateway off (SESSION_ENABLED=false); the auth and
                #    prod overlays turn it on, and scripts/session.sh makes this login in the four
                #    requests a browser makes. $KEY is the session key the callback sets, shown
                #    once; the internal check nginx asks is not proxied, so it answers 404 outside.
                curl -s {base}/api/session/status
                curl -s -o /dev/null -D - "{base}/api/session/login?next=/"
                curl -s -H "Authorization: Bearer $KEY" {base}/api/session/status
                curl -s -X POST -H "Authorization: Bearer $KEY" {base}/api/session/key/rotate
                curl -s -H "Authorization: Bearer $KEY" "{base}/api/session/audit?limit=20"
                curl -s -X POST -H "Authorization: Bearer $KEY" {base}/api/session/logout

                # 19 tools - the custom tool registry: what it holds and one tool in full, then a
                #    run of each seeded tool - the generic curl request, the service's own health,
                #    the newest model calls, and the schema-aware CLI - and finally a tool defined,
                #    run and removed again. An arg a tool does not name in a placeholder is
                #    appended to its url as a query parameter, which is how limit reaches the
                #    telemetry read; a seeded tool cannot be deleted.
                curl -s {base}/api/tools
                curl -s {base}/api/tools/curl
                curl -s -X POST {base}/api/tools/curl/run -H 'Content-Type: application/json' -d '{"args":{"url":"{base}/api/health"}}'
                curl -s -X POST {base}/api/tools/service-health/run -H 'Content-Type: application/json' -d '{}'
                curl -s -X POST {base}/api/tools/recent-telemetry/run -H 'Content-Type: application/json' -d '{"args":{"limit":5}}'
                curl -s -X POST {base}/api/tools/es-cli/run -H 'Content-Type: application/json' -d '{"args":{"args":"-i _all --list-fields"}}'
                curl -s -X POST {base}/api/tools -H 'Content-Type: application/json' -d '{"name":"Core report","description":"The overview of the whole installation","method":"GET","url":"{base}/api/reports/overview"}'
                curl -s -X POST {base}/api/tools/core-report/run -H 'Content-Type: application/json' -d '{}'
                curl -s -X DELETE {base}/api/tools/core-report

                # 20 queue - a prompt and a list of strings: defined, activated, read back, then removed
                curl -s -X POST {base}/api/queue -H 'Content-Type: application/json' -d '{"name":"summary-creation","prompt":"create a summary about the provided information","model":"llama3:latest","items":["Satellite construction with Raspberry Pi -> Hardware requirements","Satellite construction with Raspberry Pi -> Power management in space"]}'
                curl -s -X POST {base}/api/queue/summary-creation/run
                curl -s "{base}/api/queue/summary-creation/runs?limit=5"
                curl -s -X DELETE {base}/api/queue/summary-creation

                # 21 cleanup - destructive: drops the core and every document in it
                curl -s -X DELETE {base}/api/cores/{coreIndex}
                """;
        if ("text".equalsIgnoreCase(format) || "sheet".equalsIgnoreCase(format) || "sh".equalsIgnoreCase(format)) {
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_PLAIN)
                    .body(fill(sheet, base, core, coreIndex, query));
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(document(blocks(sheet), base, core, coreIndex, query));
    }

    /** The placeholders filled in: the host it was asked from, then the three names. */
    private static String fill(String text, String base, String core, String coreIndex, String query) {
        return text.replace("{base}", base)
                .replace("{coreIndex}", coreIndex)
                .replace("{core}", core)
                .replace("{query}", query);
    }

    /**
     * The sheet split into its blocks. A header line starts a block, a comment right under the
     * header continues what the block does, and a comment further down is the note of the call
     * below it, which is how the thirty pipeline runs stay labelled.
     */
    private static List<Block> blocks(String sheet) {
        List<Block> blocks = new ArrayList<>();
        Block block = null;
        String note = "";
        for (String raw : sheet.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#")) {
                Block header = header(line);
                if (header != null) {
                    block = header;
                    blocks.add(block);
                    note = "";
                } else if (block != null && block.calls.isEmpty()) {
                    block.description = block.description + " " + line.substring(1).trim();
                } else if (block != null) {
                    note = note.isEmpty() ? line.substring(1).trim() : note + " " + line.substring(1).trim();
                }
                continue;
            }
            if (block == null) {
                continue;
            }
            block.calls.add(new Call(line, note));
            note = "";
        }
        return blocks;
    }

    /** One header line read as a block: the number, then the title, then what the block does. */
    private static Block header(String line) {
        String body = line.substring(1).trim();
        int digits = 0;
        while (digits < body.length() && Character.isDigit(body.charAt(digits))) {
            digits++;
        }
        if (digits == 0 || body.length() < digits + 3) {
            return null;
        }
        // a header reads "# 7  title - what it does", with one or two spaces after the number
        if (body.charAt(digits) != ' ') {
            return null;
        }
        String rest = body.substring(digits).trim();
        int dash = rest.indexOf(" - ");
        if (dash < 0) {
            return null;
        }
        return new Block(Integer.parseInt(body.substring(0, digits)),
                rest.substring(0, dash).trim(),
                rest.substring(dash + 3).trim());
    }

    /** The whole document: the host it was asked from, the three names and every block. */
    private static String document(List<Block> blocks, String base, String core, String coreIndex, String query) {
        int calls = 0;
        for (Block block : blocks) {
            calls += block.calls.size();
        }
        StringBuilder json = new StringBuilder(16384);
        json.append("{\n");
        json.append("  ").append(name("service")).append(quote("tactical-core")).append(",\n");
        json.append("  ").append(name("object")).append(quote("help")).append(",\n");
        json.append("  ").append(name("base")).append(quote(base)).append(",\n");
        json.append("  ").append(name("core")).append(quote(core)).append(",\n");
        json.append("  ").append(name("coreIndex")).append(quote(coreIndex)).append(",\n");
        json.append("  ").append(name("query")).append(quote(query)).append(",\n");
        json.append("  ").append(name("sheet")).append(quote(base + "/api/help?format=text")).append(",\n");
        json.append("  ").append(name("blockCount")).append(blocks.size()).append(",\n");
        json.append("  ").append(name("callCount")).append(calls).append(",\n");
        json.append("  ").append(name("blocks")).append("[");
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            json.append(i == 0 ? "\n" : ",\n");
            json.append("    {\n");
            json.append("      ").append(name("number")).append(block.number).append(",\n");
            json.append("      ").append(name("title")).append(quote(block.title)).append(",\n");
            json.append("      ").append(name("description")).append(quote(block.description.trim())).append(",\n");
            json.append("      ").append(name("calls")).append("[");
            for (int j = 0; j < block.calls.size(); j++) {
                Call call = block.calls.get(j);
                json.append(j == 0 ? "\n" : ",\n");
                json.append("        {");
                json.append(name("number")).append(j + 1).append(", ");
                json.append(name("description")).append(quote(call.description)).append(", ");
                json.append(name("method")).append(call.method == null ? "null" : quote(call.method)).append(", ");
                json.append(name("path"))
                        .append(call.path == null ? "null" : quote(fill(call.path, base, core, coreIndex, query)))
                        .append(", ");
                json.append(name("command")).append(quote(fill(call.command, base, core, coreIndex, query)));
                json.append("}");
            }
            json.append("\n      ]\n    }");
        }
        json.append("\n  ]\n}\n");
        return json.toString();
    }

    /** A JSON name: the quoted key and the colon after it. */
    private static String name(String key) {
        return quote(key) + ": ";
    }

    /**
     * One JSON string. The quote and the backslash are written as character codes, so this source
     * needs no escapes of its own.
     */
    private static String quote(String text) {
        StringBuilder out = new StringBuilder();
        out.append((char) 34);
        for (char c : (text == null ? "" : text).toCharArray()) {
            if (c == 34) {
                out.append((char) 92).append((char) 34);
            } else if (c == 92) {
                out.append((char) 92).append((char) 92);
            } else if (c == 10) {
                out.append((char) 92).append('n');
            } else if (c == 13) {
                out.append((char) 92).append('r');
            } else if (c == 9) {
                out.append((char) 92).append('t');
            } else if (c >= 32) {
                out.append(c);
            }
        }
        return out.append((char) 34).toString();
    }

    /** The verb a curl call asks with: -X names one, and a curl that names none asks with GET. */
    private static String verb(String command) {
        if (!command.startsWith("curl")) {
            return null;
        }
        int flag = command.indexOf("-X ");
        if (flag < 0) {
            return "GET";
        }
        int start = flag + 3;
        int end = start;
        while (end < command.length() && !Character.isWhitespace(command.charAt(end))) {
            end++;
        }
        return command.substring(start, end);
    }

    /**
     * The path a curl call asks: everything after the {base} placeholder, up to a space, a double
     * quote or an apostrophe, so a quoted address and a trailing body do not leak into it.
     */
    private static String target(String command) {
        int at = command.indexOf("{base}");
        if (at < 0) {
            return null;
        }
        int start = at + "{base}".length();
        int end = start;
        while (end < command.length()) {
            char c = command.charAt(end);
            if (Character.isWhitespace(c) || c == '"' || c == (char) 39) {
                break;
            }
            end++;
        }
        return command.substring(start, end);
    }

    /** One block of the sheet: its number, its title, what it does and the calls it makes. */
    private static final class Block {
        private final int number;
        private final String title;
        private String description;
        private final List<Call> calls = new ArrayList<>();

        private Block(int number, String title, String description) {
            this.number = number;
            this.title = title;
            this.description = description;
        }
    }

    /** One call of a block: the command, its note, and the verb and path when it is a curl call. */
    private static final class Call {
        private final String command;
        private final String description;
        private final String method;
        private final String path;

        private Call(String command, String description) {
            this.command = command;
            this.description = description;
            this.method = verb(command);
            this.path = target(command);
        }
    }
}
