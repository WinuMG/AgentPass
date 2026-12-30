# Multi-stage build: stage 1 builds the JAR with Maven, stage 2 holds only the JRE and the JAR.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
# Resolve dependencies first so they are cached between source changes. The cache mount keeps what was already
# downloaded when the connection drops, so a second try carries on instead of starting again.
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN --mount=type=cache,target=/root/.m2 chmod +x mvnw && ./mvnw -q -B dependency:go-offline
COPY config config
COPY src src
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -q -B -DskipTests -Dcheckstyle.skip -Dspotbugs.skip -Djacoco.skip package

FROM eclipse-temurin:21-jre
# Base images are rebuilt only now and then. This adds the security updates that exist on the day of the build.
RUN apt-get update -qq && apt-get upgrade -y -qq && rm -rf /var/lib/apt/lists/*
# Ubuntu's image also holds "pebble", a service manager. It is not an apt package, so the line above never updates it, and
# its known holes stay. AgentPass does not use it.
RUN rm -rf /usr/bin/pebble /var/lib/pebble
WORKDIR /app
COPY --from=build /src/target/*.jar app.jar
# Numeric UID so Kubernetes runAsNonRoot can verify it
RUN useradd --system --uid 10001 agentpass
USER 10001
# 8080: the app. 9091: health and metrics (MANAGEMENT_PORT), for probes and Prometheus only, never public.
EXPOSE 8080 9091
ENTRYPOINT ["java", "-jar", "app.jar"]
