#!/usr/bin/env bash
set -euo pipefail

# Configuration (override via environment variables)
# Configuration (override via environment variables)
B="${B:-http://localhost:8080}"
OPENAI_BASE_URL="${OPENAI_BASE_URL:-http://host.docker.internal:11434 }"
#OPENAI_BASE_URL="${OPENAI_BASE_URL%/}/v1"
OPENAI_API_KEY="${OPENAI_API_KEY:-ollama}"
ENDPOINT="${OPENAI_BASE_URL:-http://docker.internal}"
MODEL="${MODEL:-qwen3:0.6b}"
AMODEL="${MODEL:-llama3:latest}"
FILTER="all"
VERBOSE=0


FILTER="all"
VERBOSE=0

while [[ $# -gt 0 ]]; do
  case "$1" in  
    -v|--verbose) VERBOSE=1; shift ;;
    -h|--help)
      echo "Usage: B=http://localhost:8080 ENDPOINT=local MODEL=qwen3:0.6b $0 [all|health|ideas|chat|pipeline|prompts|tools|search|session|inspect] [-v|--verbose]"
      exit 0
      ;;
    *) FILTER="$1"; shift ;;
  esac
done

GREEN='\033[0;32m'
RED='\033[0;31m'
YELLOW='\033[1;33m'
DIM='\033[2m'
NC='\033[0m'

PASSED=0
FAILED=0
LAST_BODY=""

extract_id() {
  local jq_expr="$1"
  echo "$LAST_BODY" | jq -r "$jq_expr // empty" 2>/dev/null | head -n1
}

run_test() {
  local group="$1"
  local name="$2"
  local method="$3"
  local path="$4"
  local jq_check="$5"
  local payload="${6:-}"

  LAST_BODY=""

  if [[ "$FILTER" != "all" && "$FILTER" != "$group" ]]; then
    return 0
  fi

  printf "%-48s " "[$group] $name"

  local start_ms=$(date +%s%3N 2>/dev/null || echo 0)
  local response

  if [[ -n "$payload" ]]; then
    response=$(curl -sS -w "\n%{http_code}" -X "$method" "${B}${path}" \
      -H "Content-Type: application/json" \
      -d "$payload" 2>&1) || true
  else
    response=$(curl -sS -w "\n%{http_code}" -X "$method" "${B}${path}" 2>&1) || true
  fi

  local end_ms=$(date +%s%3N 2>/dev/null || echo 0)
  local duration=""
  [[ "$start_ms" -gt 0 ]] && duration="${DIM}($((end_ms - start_ms))ms)${NC}"

  local http_code=$(echo "$response" | tail -n1)
  local body=$(echo "$response" | sed '$d')
  LAST_BODY="$body"

  if [[ ! "$http_code" =~ ^2[0-9]{2}$ ]]; then
    echo -e "${RED}FAIL${NC} [HTTP $http_code] $duration"
    echo "$body" > /tmp/api_test_last.json
    echo -e "   ${DIM}Saved full response to /tmp/api_test_last.json${NC}"
    echo "   Snippet: ${body:0:200}"
    FAILED=$((FAILED + 1))
    return 0
  fi

  if [[ -n "$jq_check" ]]; then
    if ! echo "$body" | jq -e "$jq_check" >/dev/null 2>&1; then
      echo -e "${RED}FAIL${NC} [jq: $jq_check] $duration"
      echo "$body" > /tmp/api_test_last.json
      echo -e "   ${DIM}Saved full response to /tmp/api_test_last.json${NC}"
      FAILED=$((FAILED + 1))
      return 0
    fi
  fi

  echo -e "${GREEN}PASS${NC} [HTTP $http_code] $duration"
  if [[ "$VERBOSE" -eq 1 ]]; then
    echo "$body" | jq -C . 2>/dev/null | head -n 20 || echo "${body:0:300}"
  fi
  PASSED=$((PASSED + 1))
}

echo -e "${YELLOW}Target:${NC} $B  |  ${YELLOW}Model:${NC} $MODEL ($ENDPOINT)  |  ${YELLOW}Filter:${NC} $FILTER"
echo "--------------------------------------------------------------------------------"

# ==============================================================================
# 0. PRE-FLIGHT & INSTALLATION CHECKS
# ==============================================================================
run_test "health" "System health (Ollama, ES, cores, personas)" "GET" "/api/health" \
  'type == "object"'

run_test "health" "Verify $MODEL is served by $ENDPOINT" "GET" "/api/models" \
  "tostring | contains(\"$MODEL\")"

run_test "health" "API help contract (JSON blocks)" "GET" "/api/help" \
  'type == "object"'

run_test "health" "API help curl sheet (text)" "GET" "/api/help?format=text" ""
run_test "health" "Chat UI page (/chat)" "GET" "/chat" ""

# ==============================================================================
# 1. IDEAS LIFECYCLE (PINNED TO $ENDPOINT / $MODEL)
# ==============================================================================
run_test "ideas" "Generate ideas ($MODEL)" "POST" "/api/network/ideas" \
  'type == "object" or type == "array"' \
  "{\"prompt\":\"win-win situations that support ocean cleanup\",\"count\":2,\"model\":\"$AMODEL\"}"

run_test "ideas" "Search ideas (v1)" "POST" "/api/network/ideas/search" \
  '. != null' \
  "{\"prompt\":\"win-win situations that support ocean cleanup\",\"runVersion\":1,\"limit\":5,\"endpoint\":\"$ENDPOINT\",\"model\":\"$MODEL\"}"

run_test "ideas" "Expand ideas to (6 steps)" "POST" "/api/network/ideas/expand" \
  '. != null' \
  "{\"prompt\":\"win-win situations that support ocean cleanup\",\"runVersion\":1,\"steps\":6,\"endpoint\":\"$ENDPOINT\",\"model\":\"$MODEL\"}"

# ==============================================================================
# 2. NETWORK CHAT & TOOL INTEGRATION (PINNED TO $ENDPOINT / $MODEL)
# ==============================================================================
run_test "chat" "Chat: Complex (goals, categories)" "POST" "/api/network/chat" \
  'type == "object" and (length > 0)' \
  "{\"prompt\":\"list 2  win win situations\",\"categories\":[\"major polution emmiters\",\"local economy\"],\"goals\":[\"cut plastic polution\"],\"count\":2,\"model\":\"$AMODEL\"}"
CONV_ID=$(extract_id '.conversation // .conversationId // .id')
CONV_ID="${CONV_ID:-conv_sample}"
COMPLEX_PROJ_ID=$(extract_id '.projectId // .project.id // .manifestId')

run_test "chat" "Chat: Continued ($CONV_ID)" "POST" "/api/network/chat" \
  '. != null' \
  "{\"conversation\":\"$CONV_ID\",\"model\":\"$AMODEL\",\"messages\":[{\"role\":\"user\",\"content\":\"microplastics in marine food webs and marine conservation\"}]}"

run_test "chat" "Chat: Basic prompt ($MODEL)" "POST" "/api/network/chat" \
  '. != null' \
  "{\"prompt\":\"microplastics in marine food webs and marine conservation\",\"model\":\"$AMODEL\"}"

run_test "chat" "Chat: Single subtask tool" "POST" "/api/network/chat" \
  '. != null' \
  "{\"prompt\":\"microplastics in marine food webs and marine conservation\",\"model\":\"$AMODEL\"}"

run_test "chat" "Chat: Chunk & budget limits" "POST" "/api/network/chat" \
  '. != null' \
  "{\"prompt\":\"microplastics in marine food webs and marine conservation\",\"chunkChars\":2000,\"budgetChars\":4000 ,\"model\":\"$AMODEL\"}"

###\"tools\":[{\"subtask\":\"t1\",\"tool\":\"es-cli\",\"args\":{\"args\":\"-i knowledge_core_verify -q \\\"prevent plastic polution\\\" --dry-run\"}}]
# ==============================================================================
# 3. PIPELINE LIFECYCLE (CRUD + RUN + CLEANUP)
# ==============================================================================
run_test "pipeline" "List pipeline components" "GET" "/api/pipeline/components" '. != null'
run_test "pipeline" "Seed default pipelines" "POST" "/api/pipeline/seed" '. != null' '{}'
run_test "pipeline" "List pipelines" "GET" "/api/pipeline" '. != null'


PIPE_ID=$(extract_id '.id // .pipelineId // .pipeline.id')

if [[ -n "$PIPE_ID" ]]; then
  run_test "pipeline" "Get pipeline ($PIPE_ID)" "GET" "/api/pipeline/$PIPE_ID" '. != null'
  run_test "pipeline" "Add step to pipeline" "POST" "/api/pipeline/$PIPE_ID/steps" \
    '. != null' \
    "{\"name\":\"step-1\",\"type\":\"transform\",\"config\":{\"endpoint\":\"$ENDPOINT\",\"model\":\"$MODEL\"}}"

  STEP_ID=$(extract_id '.stepId // .id // .steps[-1].id')

  run_test "pipeline" "Run pipeline ($PIPE_ID)" "POST" "/api/pipeline/$PIPE_ID/run" \
    '. != null' \
    "{\"endpoint\":\"$ENDPOINT\",\"model\":\"$MODEL\"}"

  [[ -n "$STEP_ID" ]] && run_test "pipeline" "Delete step ($STEP_ID)" "DELETE" "/api/pipeline/$PIPE_ID/steps/$STEP_ID" ""
  run_test "pipeline" "Delete test pipeline ($PIPE_ID)" "DELETE" "/api/pipeline/$PIPE_ID" ""
fi

# ==============================================================================
# 4. PROMPT VERSIONING LIFECYCLE (CRUD + ACTIVATE + CLEANUP)
# ==============================================================================
run_test "prompts" "List p  rompts" "GET" "/api/prompts" '. != null'

# PROMPT_ID stammt aus deinem vorherigen Schritt:
PROMPT_ID=$(extract_id '.id // .promptId // .prompt.id')

if [[ -n "$PROMPT_ID" ]]; then
  RESPONSE=$(curl -s http://localhost:8080/api/prompts)

  # Gezielt nach dem Prompt mit der passenden ID filtern
  CURRENT_VERSION=$(echo "$RESPONSE" | jq -r --arg id "$PROMPT_ID" '.prompts[] | select(.id == $id) | .versions // 0')

  # Fallback, falls jq nichts zurückgibt (z.B. wenn der Prompt noch nicht existiert)
  CURRENT_VERSION=${CURRENT_VERSION:-0}
  NEXT_VERSION=$((CURRENT_VERSION + 1))

  run_test "prompts" "Create prompt v${NEXT_VERSION}" "POST" "/api/prompts/$PROMPT_ID/versions" \
    '. != null' \
    '{"content": "Summarize concisely in 3 bullets: {{input}}"}'

  run_test "prompts" "List prompt versions" "GET" "/api/prompts/$PROMPT_ID/versions" \
    '. != null'

  run_test "prompts" "Activate prompt" "POST" "/api/prompts/$PROMPT_ID/activate" \
    '. != null' \
    "{\"version\": $NEXT_VERSION}"

  run_test "prompts" "Get active prompt" "GET" "/api/prompts/$PROMPT_ID/active" \
    '. != null'

  run_test "prompts" "Delete test prompt ($PROMPT_ID)" "DELETE" "/api/prompts/$PROMPT_ID"
fi


# ==============================================================================
# 5. TOOLS, TEXT & SOLUTION (PINNED TO $ENDPOINT / $MODEL)
# ==============================================================================
run_test "tools" "List tools" "GET" "/api/tools" '. != null'
run_test "tools" "Get text transform modes" "GET" "/api/text/modes" '. != null'
run_test "tools" "Transform text ($MODEL)" "POST" "/api/text/transform" \
  '. != null' \
  "{\"text\":\"Microplastics accumulate in marine food webs.\",\"mode\":\"improve\",\"endpoint\":\"$ENDPOINT\",\"model\":\"$MODEL\"}"

# ==============================================================================
# 6. SEARCH & INSIGHTS (PINNED TO $ENDPOINT / $MODEL)
# ==============================================================================


SEARCH_PAYLOAD="{\"query\":\"prevent plastic pollution\",\"index\":\"knowledge_core_verify\",\"limit\":5,\"endpoint\":\"$ENDPOINT\",\"model\":\"$MODEL\"}"
run_test "search" "Search core" "POST" "/api/search" '. != null' "$SEARCH_PAYLOAD"
run_test "search" "Search tags" "POST" "/api/search/tags" '. != null' "$SEARCH_PAYLOAD"
run_test "search" "Search summary ($MODEL)" "POST" "/api/search/summary" '. != null' "$SEARCH_PAYLOAD"
run_test "search" "Search questions ($MODEL)" "POST" "/api/search/questions" '. != null' "$SEARCH_PAYLOAD"
run_test "search" "Search keywords ($MODEL)" "POST" "/api/search/keywords" '. != null' "$SEARCH_PAYLOAD"
run_test "search" "Search inventory" "POST" "/api/search/inventory" '. != null' "$SEARCH_PAYLOAD"
run_test "search" "Search gaps ($MODEL)" "POST" "/api/search/gaps" '. != null' "$SEARCH_PAYLOAD"

#============================================================================


#7. SESSION & SECURITY AUDIT (NON-DESTRUCTIVE)


#==============================================================================

run_test "session" "Session status" "GET" "/api/session/status" '. != null'
run_test "session" "Active sessions" "GET" "/api/session/sessions" '. != null'
run_test "session" "Session audit log" "GET" "/api/session/audit" '. != null'
run_test "session" "Internal session validate" "GET" "/internal/session/validate" '. != null'

#==============================================================================


#8. DOWNSTREAM STATE, TELEMETRY & EXPORTS


#==============================================================================

run_test "inspect" "Get projects (limit 5)" "GET" "/api/projects?limit=5" '. != null'
PROJECT_ID="${COMPLEX_PROJ_ID:-$(extract_id '(if type == "array" then .[0].id else (.projects[0].id // .items[0].id // .data[0].id // .id) end)')}"
PROJECT_ID="${PROJECT_ID:-proj_1a2b3c4d_24}"
run_test "inspect" "Get project ($PROJECT_ID)" "GET" "/api/projects/$PROJECT_ID" '. != null'
run_test "inspect" "Get conversation state ($CONV_ID)" "GET" "/api/network/state/$CONV_ID" '. != null'
run_test "inspect" "Get network log (plan)" "GET" "/api/network/log?kind=plan&limit=5" '. != null'
run_test "inspect" "Get network log (persona)" "GET" "/api/network/log?kind=persona&limit=50" '. != null'
run_test "inspect" "Get network genomes" "GET" "/api/network/genomes?limit=20" '. != null'
run_test "inspect" "Get telemetry (limit 5)" "GET" "/api/telemetry?limit=5" '. != null'
run_test "inspect" "Get fastest LLM ranking" "GET" "/api/llm/fastest" '. != null'
run_test "inspect" "Get overview report" "GET" "/api/reports/overview" '. != null'
run_test "inspect" "Export core 'verify' (NDJSON)" "GET" "/api/export/cores/verify?format=ndjson&limit=100" ""
echo "--------------------------------------------------------------------------------"
echo -e "Summary: ${GREEN}$PASSED Passed${NC}, ${RED}$FAILED Failed${NC}"
[[ "$FAILED" -eq 0 ]]
