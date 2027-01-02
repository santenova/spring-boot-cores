#!/usr/bin/env bash
# The stack, started with whichever overlays this session needs: one command instead of a long
# docker compose -f ... line, and the same file order every time.
#
# The compose files are in docker/, next to the Dockerfile they build and the nginx and npm folders
# they use. Compose resolves every path in them against that folder, so the one thing to remember
# from here is the -f: this script passes it for every command, and so does anything else that wants
# a plain compose call.
#
#   ./start.sh --up             the development stack: gateway off, no Ollama port published
#   ./start.sh --auth           the session gateway on, so every call needs a Keycloak login
#   ./start.sh --gpu            the NVIDIA card handed to the Ollama container (Linux, WSL2); needs
#                               the NVIDIA Container Toolkit, and without it the stack starts on the
#                               CPU with the install lines printed above the run
#   ./start.sh --lan            Ollama on 0.0.0.0:11434, for another device on the network
#   ./start.sh --prod           the production shape: nothing published for Ollama, gateway on
#   ./start.sh --auth --gpu     any of them together, applied in the order gpu, auth, lan, prod
#
#   ./start.sh --build          rebuild the images first
#   ./start.sh --stop           docker compose down, the volumes (indices, models, realm) kept
#   ./start.sh --logs app       follow one service, or all of them
#   ./start.sh --ps             what is running
#
#   ./start.sh --scripts        the scripts of scripts/, one line each
#   ./start.sh --run verify     run one of them; everything after its name is passed to it, so
#                               ./start.sh --run verify http://localhost:8080 works as it does alone
#
# With no argument at all it prints that menu instead of starting anything.
#
# A .env file next to this script is the one that is read - compose would look for it in docker/,
# so it is passed explicitly - and SESSION_MODE, OLLAMA_CHAT_MODEL, KEYCLOAK_* and the rest are set
# there rather than on this line. --lan and --prod both change the Ollama port mapping and
# contradict each other: whichever is named last wins, and that is prod.

set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$HERE"

# The compose files, all in docker/ so their paths stay relative to that one folder. Every command
# below starts with these flags.
ENV_FILE=""
[ -f "$HERE/.env" ] && ENV_FILE="--env-file .env"

export $(cat .env | grep -E -v '(^#|\ )' .env | xargs)





# One line of what a script does: the first comment under its shebang, without the script's own
# name in front of it - the column beside it already says which file this is.
describe() {
  awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; exit }' "$1" \
    | sed -E "s#^scripts/$(basename "$1")[[:space:]]*-[[:space:]]*##"
}

# The scripts beside this one, which it can run: read straight out of scripts/, so a script added
# there is listed and runnable here without an edit to this file.
list_scripts() {
  printf '
  scripts/ - run one with ./start.sh --run <name> [args...]

'
  for file in "$HERE"/scripts/*.sh; do
    [ -f "$file" ] || continue
    printf '    %-26s %s
' "$(basename "$file")" "$(describe "$file")"
  done
}

usage() {
  cat <<'EOF'
start.sh - the stack with whichever overlays this session needs, and the scripts beside it

  ./start.sh --up             the development stack: gateway off, no Ollama port published
  ./start.sh --auth           the session gateway on: a Keycloak login on every call
  ./start.sh --gpu            the NVIDIA card handed to the Ollama container (Linux, WSL2)
                              needs the NVIDIA Container Toolkit; without it the run starts on the CPU
  ./start.sh --lan            Ollama on 0.0.0.0:11434, for another device on the network
  ./start.sh --prod           the production shape: nothing published for Ollama, gateway on

  ./start.sh --build          rebuild the images first
  ./start.sh --stop           docker compose down, the volumes (indices, models, realm) kept
  ./start.sh --logs app       follow one service, or all of them
  ./start.sh --ps             what is running

  ./start.sh --scripts        the scripts of scripts/, with what each one does
  ./start.sh --run verify     run one of them; everything after its name is passed to it

No argument prints this menu.
EOF
  list_scripts
}

ACTION="up"
BUILD=""
SERVICE=""
WANT_AUTH=0
WANT_GPU=0
WANT_LAN=0
WANT_PROD=0
RUN_SCRIPT=""
RUN_ARGS=()

# No argument is the menu, not a run: the stack is asked for with --up, so nothing starts by accident.
if [ "$#" -eq 0 ]; then
  usage
  exit 0
fi

while [ "$#" -gt 0 ]; do
  case "$1" in
    --auth) WANT_AUTH=1 ;;
    --gpu) WANT_GPU=1 ;;
    --lan) WANT_LAN=1 ;;
    --prod) WANT_PROD=1 ;;
    --up|--dev) ACTION="up" ;;
    --build) BUILD="--build" ;;
    --stop) ACTION="down" ;;
    --logs) ACTION="logs" ;;
    --ps) ACTION="ps" ;;
    --scripts|--list) ACTION="scripts" ;;
    --run)
      shift
      if [ "$#" -eq 0 ]; then
        echo "start.sh: --run needs the name of a script of scripts/ (try --scripts)" >&2
        exit 1
      fi
      RUN_SCRIPT="$1"
      shift
      # Everything after the script's name belongs to the script, not to this one.
      RUN_ARGS=("$@")
      ACTION="run"
      break
      ;;
    -h|--help) usage; exit 0 ;;
    -*) echo "start.sh: unknown option $1 (try --help)" >&2; exit 1 ;;
    *) SERVICE="$1" ;;
  esac
  shift
done

# The two actions that are not compose calls at all: the list of the scripts, and one of them run.
# Both are answered before the card is probed, since neither starts a container.
case "$ACTION" in
  scripts) list_scripts; exit 0 ;;
  run)
    NAME="${RUN_SCRIPT%.sh}"
    FILE="$HERE/scripts/$NAME.sh"
    if [ ! -f "$FILE" ]; then
      echo "start.sh: no scripts/$NAME.sh (try --scripts)" >&2
      exit 1
    fi
    exec bash "$FILE" "${RUN_ARGS[@]+"${RUN_ARGS[@]}"}"
    ;;
esac

# A GPU overlay only works when the daemon can hand out a device, and that needs the NVIDIA Container
# Toolkit beside the driver. nvidia-smi answering on the host proves the driver, not the toolkit: with
# the driver alone, compose fails with 'could not select device driver "nvidia" with capabilities:
# [[gpu]]'. So the card is probed first, and a host without the toolkit starts on the CPU instead of
# failing - with the install lines it needs printed above the run.
gpu_ready() {
  command -v docker >/dev/null 2>&1 || return 1
  docker info --format '{{json .Runtimes}}' 2>/dev/null | grep -q '"nvidia"' && return 0
  docker info --format '{{.DefaultRuntime}}' 2>/dev/null | grep -q nvidia && return 0
  return 1
}

gpu_help() {
  cat <<'EOF'
start.sh: this host cannot hand the NVIDIA card to a container yet.

  nvidia-smi answers, so the driver is here. What is missing is the NVIDIA Container Toolkit, the
  part Docker talks to; without it the run fails with 'could not select device driver "nvidia"'.

    # Debian, Ubuntu
    curl -fsSL https://nvidia.github.io/libnvidia-container/gpgkey \
      | sudo gpg --dearmour -o /usr/share/keyrings/nvidia-container-toolkit-keyring.gpg
    curl -s -L https://nvidia.github.io/libnvidia-container/stable/deb/nvidia-container-toolkit.list \
      | sed 's#deb https://#deb [signed-by=/usr/share/keyrings/nvidia-container-toolkit-keyring.gpg] https://#g' \
      | sudo tee /etc/apt/sources.list.d/nvidia-container-toolkit.list
    sudo apt-get update && sudo apt-get install -y nvidia-container-toolkit
    sudo nvidia-ctk runtime configure --runtime=docker
    sudo systemctl restart docker

    # Fedora, RHEL
    sudo dnf install -y nvidia-container-toolkit
    sudo nvidia-ctk runtime configure --runtime=docker
    sudo systemctl restart docker

  Then check it - this has to print the card:

    docker run --rm --gpus all nvidia/cuda:12.4.0-base-ubuntu22.04 nvidia-smi

  On Windows run all of it inside WSL2, with Docker Desktop's WSL integration on; macOS cannot pass
  a card through at all, and the fast path there is the Ollama installed on the host itself.

EOF
}

# The other way the card fails, once the toolkit is installed: the daemon resolves devices through
# CDI, and no NVIDIA spec describing this machine has been generated, so it finds no GPU vendor at
# all. One command writes that spec; the runtime is the alternative for a daemon that prefers it.
cdi_help() {
  cat <<'EOF'
start.sh: Docker found no GPU vendor in its CDI configuration.

  The NVIDIA Container Toolkit is installed, but no CDI spec describing this card exists, so the
  daemon has nothing to read when a container asks for a device. Write the spec and check it:

    sudo nvidia-ctk cdi generate --output=/etc/cdi/nvidia.yaml
    nvidia-ctk cdi list          # has to name nvidia.com/gpu=0
    sudo systemctl restart docker

  The spec belongs in a folder the daemon lists as cdi-spec-dirs in /etc/docker/daemon.json;
  /etc/cdi is the toolkit's own default. If the daemon does not use CDI at all, register the
  runtime instead, which is the other way to hand the card over:

    sudo nvidia-ctk runtime configure --runtime=docker
    sudo systemctl restart docker

  Then run it again, and check the card inside the container:

    ./start.sh --gpu
    docker compose -f docker/docker-compose.yml exec ollama nvidia-smi

EOF
}

# The run itself is the last probe: a card that is installed but unusable fails here, and the two
# failures Docker reports each have their own fix. Anything else is left as compose printed it.
explain_failure() { # explain_failure <output file>
  if grep -q 'failed to discover GPU vendor from CDI' "$1" 2>/dev/null; then
    cdi_help
  elif grep -q 'could not select device driver' "$1" 2>/dev/null; then
    gpu_help
  fi
}

# The files in one fixed order - gpu, auth, lan, prod - whatever order the flags were typed in.
FILES=(-f docker/docker-compose.yml)
if [ "$WANT_GPU" = 1 ]; then
  # down, logs and ps never create a container, so only a run has to be able to see the card
  if [ "$ACTION" = "up" ] && ! gpu_ready; then
    gpu_help
    echo "start.sh: starting without the card, so the models run on the CPU." >&2
  else
    FILES+=(-f docker/docker-compose.gpu.yml)
  fi
fi
[ "$WANT_AUTH" = 1 ] && FILES+=(-f docker/docker-compose.auth.yml)
[ "$WANT_LAN" = 1 ] && FILES+=(-f docker/docker-compose.lan.yml)
[ "$WANT_PROD" = 1 ] && FILES+=(-f docker/docker-compose.prod.yml)

case "$ACTION" in
  up)
    # Not exec'd: a run that fails on the card is read back, so the fix is printed under the error
    # instead of leaving the raw daemon line as the last word. Every other action still execs.
    OUT="$(mktemp)"
    trap 'rm -f "$OUT"' EXIT
    set +e
    docker compose $ENV_FILE "${FILES[@]}" up -d $BUILD $SERVICE 2>&1 | tee "$OUT"
    STATUS=${PIPESTATUS[0]}
    set -e
    [ "$STATUS" -eq 0 ] || explain_failure "$OUT"
    exit "$STATUS"
    ;;
  down) exec docker compose $ENV_FILE "${FILES[@]}" down ;;
  logs) exec docker compose $ENV_FILE "${FILES[@]}" logs -f $SERVICE ;;
  ps) exec docker compose $ENV_FILE "${FILES[@]}" ps ;;
esac
