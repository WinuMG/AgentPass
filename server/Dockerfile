# Multi-stage build: stage 1 builds the JAR with Maven, stage 2 holds only the JRE and the JAR.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
# Resolve dependencies first so they are cached between source changes
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw -q -B dependency:go-offline
COPY config config
COPY src src
RUN ./mvnw -q -B -DskipTests -Dcheckstyle.skip -Dspotbugs.skip -Djacoco.skip package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/*.jar app.jar
# Numeric UID so Kubernetes runAsNonRoot can verify it
RUN useradd --system --uid 10001 agentpass
USER 10001
# 8080: the app. 9091: health and metrics (MANAGEMENT_PORT), for probes and Prometheus only, never public.
EXPOSE 8080 9091
ENTRYPOINT ["java", "-jar", "app.jar"]
