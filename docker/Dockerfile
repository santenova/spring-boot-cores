# The service image. One stage, because the jar is built here and the entrypoint starts it: the
# README's "Works for me" block does the same two steps by hand, mvn clean package and then the jar
# in the background with its output in tactical.log. Building at image build time is what keeps a
# container start short - the build is paid once per image, not on every up.
#
# The file lives in docker/, next to the compose files that build it. Its build context is the
# project root - docker/docker-compose.yml sets context: .. - so every COPY below names a path from
# there, and the .dockerignore Docker reads is the one at the root, next to the pom.

FROM maven:3.9-eclipse-temurin-21
WORKDIR /app

# The pom first, so the dependencies are resolved in their own layer and a change to a source file
# rebuilds the jar without downloading them again
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
# RUN mvn -q -B dependency:resolve dependency:resolve-plugins
# sample-data sits at the project root and the pom declares it as a resource, so it is copied
# with the sources; without it the personas are missing and the service starts with an empty
# registry
COPY src ./src
COPY sample-data ./sample-data

# The jar itself, built once here: a container start then only runs it. Rebuild the image
# (./start.sh --build) after changing a source file, or start the container with REBUILD=true to
# have the entrypoint run mvn package again on the sources it was given.
RUN mvn -q -B clean package -DskipTests

# The scripts folder comes in whole, so the README's commands run inside the container as well -
# docker compose exec app scripts/verify.sh - and session.sh sits next to them, which is what those
# scripts source for the Keycloak login. The entrypoint is installed on the PATH as well, because
# that is what the container starts.
COPY scripts ./scripts
RUN chmod +x ./scripts/*.sh

COPY scripts/entrypoint.sh /usr/local/bin/entrypoint.sh
RUN chmod +x /usr/local/bin/entrypoint.sh

# curl is what the entrypoint's health wait polls with, so it is installed rather than assumed
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/*

# 8080 answers the API, the documentation page at / and the chat page at /chat
EXPOSE 8080
ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
