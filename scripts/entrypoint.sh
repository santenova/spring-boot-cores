#!/usr/bin/env bash
# The service container's entrypoint: start the jar the image already built, and stay in the
# foreground so its log reaches docker compose logs.
#
# The build happens in the image (see the Dockerfile), not here, so a start is seconds rather than
# the minutes mvn package takes. REBUILD=true runs the build again on the sources in the image, for
# a run that has to be certain the jar matches them.
set -euo pipefail

cd /app

JAR="target/tactical-core-0.1.0.jar"
if [ -f "$JAR" ] && [ "${REBUILD:-false}" != "true" ]; then
  echo "using the jar built into the image: $JAR"
else
  echo "building the jar: mvn package (REBUILD=true asked for it)"
  mvn -q clean package -DskipTests
fi

echo "starting the jar: its own lines follow once the port answers"
nohup java -jar target/tactical-core-0.1.0.jar > tactical.log 2>&1 &
JAR_PID=$!

# 2  wait for the port instead of guessing a sleep: health answers when it is ready, and it names
# both dependencies, so a cluster that is not up yet is visible in that answer rather than here
waited=0
until curl -sf http://localhost:8080/api/health > /dev/null; do
  if ! kill -0 "$JAR_PID" 2>/dev/null; then
    echo "tactical-core exited before it answered; its log follows" >&2
    cat tactical.log >&2
    exit 1
  fi
  sleep 1
  waited=$((waited + 1))
  if [ $((waited % 10)) -eq 0 ]; then
    echo "still waiting for http://localhost:8080/api/health (${waited}s so far)"
  fi
done

echo "tactical-core is answering on http://localhost:8080"

# The jar is in the background, so this script has to stay in the foreground: following its log
# keeps the container alive and puts every line of the service on docker compose logs
trap 'kill "$JAR_PID" 2>/dev/null || true; exit 0' TERM INT
tail -n +1 -f tactical.log
