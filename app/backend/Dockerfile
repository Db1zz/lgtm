FROM maven:3.9-eclipse-temurin-25 AS jar-build

WORKDIR /workspace

COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY src src

RUN ./mvnw -q clean package -DskipTests

FROM emscripten/emsdk:3.1.51 AS emscripten

FROM eclipse-temurin:25-jre-jammy AS runtime

USER root

RUN apt-get update \
    && apt-get install -y --no-install-recommends python3 \
    && rm -rf /var/lib/apt/lists/*

RUN useradd --create-home --uid 1001 appuser \
    && mkdir -p /tmp/emsdk-cache \
    && chown -R appuser:appuser /tmp/emsdk-cache

ENV WASM_EMXX=/emsdk/upstream/emscripten/em++
ENV EM_CACHE=/tmp/emsdk-cache
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"

WORKDIR /app

COPY --from=emscripten /emsdk /emsdk
COPY --from=jar-build --chown=appuser:appuser /workspace/target/lgtm-app-*.jar app.jar

EXPOSE 8080

USER appuser

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
