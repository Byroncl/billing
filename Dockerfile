# syntax=docker/dockerfile:1

# ---- build stage: JDK 21 + Maven wrapper (tests run separately: ./mvnw -B test) ----
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace

# Dependency layer first, so source changes do not re-download the world.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline -DskipTests

COPY src/ src/
RUN ./mvnw -B -q package -DskipTests \
    && java -Djarmode=tools -jar target/kodicia-billing-*.jar extract --layers --launcher --destination /workspace/layers

# ---- runtime stage: JRE only, non-root, layered jar ----
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S -G app -H -h /app app
WORKDIR /app

COPY --from=build --chown=app:app /workspace/layers/dependencies/ ./
COPY --from=build --chown=app:app /workspace/layers/spring-boot-loader/ ./
COPY --from=build --chown=app:app /workspace/layers/snapshot-dependencies/ ./
COPY --from=build --chown=app:app /workspace/layers/application/ ./

USER app
EXPOSE 8080
# No secrets here: DB_*, JWT_SECRET, GATEWAY_CREDENTIALS_KEY, ... are injected at run time (see docker-compose.yml).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
