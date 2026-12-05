# Phase 11.2: the gateway image. Distroless Java 21, non-root, no shell, no package manager.
#
# Build the jar first (./mvnw -B -ntp -pl gateway-api -am package -DskipTests), then:
#   docker build -f gateway-api/Dockerfile -t ai-gateway:local .
# The jar is extracted into Spring Boot layers so a code change rebuilds only the last layer.
#
# No HEALTHCHECK: there is no shell or curl in the image, on purpose. The orchestrator probes the actuator:
# liveness /actuator/health/liveness, readiness /actuator/health/readiness, on the management port when one is set.
# No key, no credential and no configuration with secrets is copied in: everything comes from the environment
# (Secrets Manager into the task definition, plan 11.5).

# Console build stage: the React console is baked into the image and served same-origin by Spring (static resources).
# OIDC issuer, client id and API base are runtime config (GATEWAY_CONSOLE_OIDC_ISSUER, GATEWAY_CONSOLE_OIDC_CLIENT_ID,
# GATEWAY_CONSOLE_API_BASE), served at /console-config.js, so the same image works locally and live.
FROM node:24-slim AS console
WORKDIR /console
COPY gateway-console/package.json gateway-console/package-lock.json ./
RUN npm ci
COPY gateway-console/index.html gateway-console/tsconfig.json gateway-console/vite.config.ts ./
COPY gateway-console/public ./public
COPY gateway-console/src ./src
RUN npm run build

FROM eclipse-temurin:21-jre AS extract
WORKDIR /build
COPY gateway-api/target/gateway-api-0.1.0-SNAPSHOT-exec.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM gcr.io/distroless/java21-debian12:nonroot
WORKDIR /app
COPY --from=extract /build/extracted/dependencies/ ./
COPY --from=extract /build/extracted/spring-boot-loader/ ./
COPY --from=extract /build/extracted/snapshot-dependencies/ ./
COPY --from=extract /build/extracted/application/ ./
# Spring serves classpath:/static/ ; the launcher puts BOOT-INF/classes on the classpath.
COPY --from=console /console/dist/ ./BOOT-INF/classes/static/
USER nonroot:nonroot
EXPOSE 8080 9464
# MaxRAMPercentage: the heap follows the task's memory limit instead of the host's.
# The process is PID 1 and receives SIGTERM directly; Spring's graceful shutdown drains in-flight requests.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "org.springframework.boot.loader.launch.JarLauncher"]
