# syntax=docker/dockerfile:1
# VACHAN auditor: Java 21 LTS + Spring Boot. The React console is prebuilt and
# committed under src/main/resources/static, so the image never needs Node.

# Stage 1: build the JAR, run the JUnit suite, and train the Tier-2 model once.
# The cache mount keeps downloaded Maven artifacts between builds, so a rebuild
# (or a retry after a dropped download) does not fetch everything again.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
COPY config ./config
COPY data ./data
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q package \
 && java -jar target/vachan-auditor-0.1.0.jar train

# Stage 2: minimal JRE runtime, non-root.
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN apk add --no-cache curl \
 && addgroup -S vachan && adduser -S vachan -G vachan
COPY --from=build /build/target/vachan-auditor-0.1.0.jar /app/app.jar
COPY --from=build /build/artifacts ./artifacts
COPY config ./config
COPY data ./data
# The committed benchmark report, so the console's Benchmark page has numbers before any run.
COPY reports ./reports
RUN chown -R vachan:vachan /app
USER vachan

ENV HOST=0.0.0.0 PORT=8000 JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8000

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
  CMD curl -fsS "http://127.0.0.1:${PORT}/healthz" || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
# `serve` runs the API + console. `all` runs the benchmark and exits on the invariant gates.
CMD ["serve"]
