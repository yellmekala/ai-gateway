# Phase 11.2: the usage-aggregator image (the second deployable). Distroless Java 21, non-root, no shell, no package manager.
#
# Build the jar first (./mvnw -B -ntp -pl usage-aggregator package -DskipTests), then:
#   docker build -f usage-aggregator/Dockerfile -t usage-aggregator:local .
# The jar is extracted into Spring Boot layers so a code change rebuilds only the last layer.
#
# No HEALTHCHECK: there is no shell or curl in the image, on purpose. The orchestrator probes the actuator:
# liveness /actuator/health/liveness, readiness /actuator/health/readiness, on the management port when one is set.
# No key, no credential and no configuration with secrets is copied in: everything comes from the environment
# (Secrets Manager into the task definition, plan 11.5).

FROM eclipse-temurin:21-jre AS extract
WORKDIR /build
COPY usage-aggregator/target/usage-aggregator-0.1.0-SNAPSHOT-exec.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM gcr.io/distroless/java21-debian12:nonroot
WORKDIR /app
COPY --from=extract /build/extracted/dependencies/ ./
COPY --from=extract /build/extracted/spring-boot-loader/ ./
COPY --from=extract /build/extracted/snapshot-dependencies/ ./
COPY --from=extract /build/extracted/application/ ./
USER nonroot:nonroot
EXPOSE 8090 9465
# MaxRAMPercentage: the heap follows the task's memory limit instead of the host's.
# The process is PID 1 and receives SIGTERM directly; Spring's graceful shutdown drains in-flight requests.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "org.springframework.boot.loader.launch.JarLauncher"]
