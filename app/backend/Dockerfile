FROM emscripten/emsdk:3.1.51

USER root

RUN apt-get update \
    && apt-get install -y --no-install-recommends openjdk-25-jre-headless \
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

# -----------------------------------------------------------------------------
# Runtime stage: runs the Spring Boot backend on the official, pinned Eclipse
# Temurin JRE image instead of the apt-installed openjdk-25-jre-headless
# package used in the emscripten/emsdk stage above (stage 0, left untouched).
#
# That stage 0 is still required here at *runtime*, not just at build time:
# WasmCompilationService invokes `em++` as a live subprocess for every
# "compile" API request (on-demand WASM compilation of user-submitted C++),
# so its toolchain directory (/emsdk) is copied in below via `COPY --from=0`.
# `em++` is a python3-driven entry-point script (resolved via `command -v
# python3` on PATH at runtime), which the stock eclipse-temurin image does
# not ship, so python3 is installed explicitly for this stage only.
# -----------------------------------------------------------------------------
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

COPY --from=0 /emsdk /emsdk
COPY --chown=appuser:appuser target/lgtm-app-*.jar app.jar

EXPOSE 8080

USER appuser

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
