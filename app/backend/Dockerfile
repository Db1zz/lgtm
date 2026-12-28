FROM maven:3.9-eclipse-temurin-25 AS jar-build

WORKDIR /workspace

COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY src src

RUN ./mvnw -q clean package -DskipTests

FROM eclipse-temurin:25-jre-jammy AS runtime

USER root

RUN useradd --create-home --uid 1001 appuser

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"

WORKDIR /app

COPY --from=jar-build --chown=appuser:appuser /workspace/target/lgtm-app-*.jar app.jar
COPY --from=jar-build --chown=appuser:appuser /workspace/target/opentelemetry-javaagent.jar opentelemetry-javaagent.jar

EXPOSE 8080

USER appuser

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
