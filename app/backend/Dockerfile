FROM emscripten/emsdk:3.1.51

USER root

RUN apt-get update \
    && apt-get install -y --no-install-recommends openjdk-17-jre-headless \
    && rm -rf /var/lib/apt/lists/*

RUN useradd --create-home --uid 1001 appuser \
    && mkdir -p /tmp/emsdk-cache \
    && chown -R appuser:appuser /tmp/emsdk-cache

ENV WASM_EMXX=/emsdk/upstream/emscripten/em++
ENV EM_CACHE=/tmp/emsdk-cache
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"

WORKDIR /app

COPY --chown=appuser:appuser target/lgtm-app-*.jar app.jar

EXPOSE 8080

USER appuser

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
