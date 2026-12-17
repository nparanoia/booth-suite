# syntax=docker/dockerfile:1
FROM maven:3.9.9-eclipse-temurin-17 AS builder
WORKDIR /build

COPY pom.xml ./
COPY booth-api/pom.xml booth-api/pom.xml
COPY booth-common/pom.xml booth-common/pom.xml
COPY booth-common/booth-common-core/pom.xml booth-common/booth-common-core/pom.xml
COPY booth-common/booth-common-web/pom.xml booth-common/booth-common-web/pom.xml
COPY booth-common/booth-common-mybatis/pom.xml booth-common/booth-common-mybatis/pom.xml
COPY booth-common/booth-common-redis/pom.xml booth-common/booth-common-redis/pom.xml
COPY booth-common/booth-common-satoken/pom.xml booth-common/booth-common-satoken/pom.xml
COPY booth-gateway/pom.xml booth-gateway/pom.xml
COPY booth-user/pom.xml booth-user/pom.xml
COPY booth-product/pom.xml booth-product/pom.xml
COPY booth-trade/pom.xml booth-trade/pom.xml
COPY booth-search/pom.xml booth-search/pom.xml

COPY . .

ARG MODULE=booth-gateway
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -DskipTests -pl "${MODULE}" -am package && \
    JAR_PATH=$(find "${MODULE}/target" -maxdepth 1 -type f -name "*.jar" ! -name "*.jar.original" ! -name "*-sources.jar" | head -n 1) && \
    test -n "$JAR_PATH" && cp "$JAR_PATH" /build/app.jar

FROM eclipse-temurin:17-jre-jammy
WORKDIR /app

RUN command -v curl >/dev/null 2>&1 || (apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*) && \
    groupadd -r booth && useradd -r -g booth -s /sbin/nologin booth

ARG APP_PORT=8080
ENV APP_PORT=${APP_PORT}
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom"

RUN mkdir -p /home/booth/logs && chown -R booth:booth /home/booth
COPY --from=builder --chown=booth:booth /build/app.jar /app/app.jar
USER booth
EXPOSE ${APP_PORT}

HEALTHCHECK --interval=15s --timeout=5s --retries=8 --start-period=45s \
  CMD curl -fsS "http://127.0.0.1:${APP_PORT}/actuator/health/readiness" >/dev/null || curl -fsS "http://127.0.0.1:${APP_PORT}/actuator/health" >/dev/null || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
