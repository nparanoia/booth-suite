# syntax=docker/dockerfile:1
FROM maven:3.9.9-eclipse-temurin-17 AS builder
WORKDIR /build

COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2 mvn -B dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -DskipTests package && \
    JAR_PATH=$(find target -maxdepth 1 -type f -name "*.jar" ! -name "*.jar.original" | head -n 1) && \
    test -n "$JAR_PATH" && cp "$JAR_PATH" /build/app.jar

FROM eclipse-temurin:17-jre-jammy
WORKDIR /app

RUN command -v curl >/dev/null 2>&1 || (apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*) && \
    groupadd -r booth && useradd -r -g booth -s /sbin/nologin booth

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom"

COPY --from=builder --chown=booth:booth /build/app.jar /app/app.jar
USER booth
EXPOSE 8091

HEALTHCHECK --interval=15s --timeout=5s --retries=8 --start-period=45s \
  CMD curl -fsS "http://127.0.0.1:8091/actuator/health/readiness" >/dev/null || curl -fsS "http://127.0.0.1:8091/actuator/health" >/dev/null || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
