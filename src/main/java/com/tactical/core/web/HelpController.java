package com.tactical.core.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Prints every call the scripts make as one copy-paste curl sheet: eighteen numbered blocks, in
 * the order scripts/verify.sh and scripts/test.sh run them, so the sheet is also a runnable
 * shell script. The host is read from the request, so a sheet taken from a remote instance
 * addresses that instance, and the core and the query can be overridden, so the same sheet
 * describes your own core and your own topic.
 */
@RestController
public class HelpController {

    /**
     * GET /api/help - the whole scripted sequence, one complete command per line. Copy a line,
     * copy a block, or run the sheet as a whole:
     * bash <(curl -s http://localhost:8080/api/help)
     */
    @GetMapping(value = "/api/help", produces = MediaType.TEXT_PLAIN_VALUE)
    public String help(@RequestParam(defaultValue = "verify") String core,
                       @RequestParam(defaultValue = "microplastics in marine food webs and marine conservation") String query,
                       HttpServletRequest request) {
        String base = ServletUriComponentsBuilder.fromRequestUri(request)
                .replacePath(null)
                .replaceQuery(null)
                .build()
                .toUriString();
        String coreIndex = "knowledge_core_" + core;
        String sheet = """
                # tactical-core - every call the scripts make, as one copy-paste curl command each
                #
                # base   {base}
                # core   {core}   (index {coreIndex})
                # query  {query}
                #
                # Eighteen numbered blocks, in the order scripts/verify.sh and scripts/test.sh run
                # them, so the sheet also runs top to bottom as a script:
                #   bash <(curl -s {base}/api/help)
                #
                #   1 installation         7 insight              13 prompt enhancement
                #   2 personas             8 RAG synthesis        14 routing and solution
                #   3 chat                 9 ingest jobs          15 pipelines: all thirty, one run each
                #   4 cores               10 export and report    16 url ingest
                #   5 ingest              11 one RAG turn         17 s3 ingest
                #   6 search              12 text transforms      18 cleanup (destructive)
                #
                # Every line is complete on its own: copy one line, paste it, run it. {id} is the
                # job id printed by the submit above it. The RAG block lifts the hits array with
                # jq; without jq, paste the hits into the body by hand. Only block 18 destroys
                # anything a block before it produced.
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
                # the thirty seeded pipelines, then the lifecycle: create, add a component, run, delete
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

                # 16 url ingest - a file that already lives at an address, streamed in and indexed
                curl -sN -X POST "{base}/api/ingest/http?url={base}/api/pipeline&dryRun=true&idField=id"
                curl -s -X POST "{base}/api/ingest/http?url={base}/api/pipeline&index=help_http&idField=id&stream=false"
                curl -s "{base}/api/ingest/log?limit=5"

                # 17 s3 ingest - the tenant profiles, one prefix, one key, then a profile defined and removed
                curl -s {base}/api/ingest/s3/profiles
                curl -sN -X POST "{base}/api/ingest/s3?prefix=exports/"
                curl -s -X POST "{base}/api/ingest/s3?stream=false&keys=exports/orders.json&idField=id"
                curl -s -X POST {base}/api/ingest/s3/profiles -H 'Content-Type: application/json' -d '{"id":"acme","tenant":"acme","endpoint":"http://localhost:9000","region":"us-east-1","bucket":"acme-docs","accessKey":"minioadmin","secretKey":"minioadmin","pathStyle":true}'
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
