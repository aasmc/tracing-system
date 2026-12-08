ARG MAVEN_IMAGE=maven:3.9.11-eclipse-temurin-25
ARG RUNTIME_IMAGE=eclipse-temurin:25-jre-alpine

FROM ${MAVEN_IMAGE} AS build
WORKDIR /workspace
COPY tcs-v2/ tcs-v2/
COPY opentelemetry-demo/ opentelemetry-demo/
ARG MODULE
RUN --mount=type=cache,target=/root/.m2,sharing=locked test -n "${MODULE}" \
    && rm -f /root/.m2/repository/ru/aasmc/*/0.1.0-SNAPSHOT/maven-metadata-local.xml \
    && mvn -f tcs-v2/pom.xml -pl otlp-kafka-export-tracing-starter,tc-ingester,tc-query-api,tc-test-infra -am install -DskipTests \
    && mvn -f opentelemetry-demo/pom.xml -pl "${MODULE}" -am package -DskipTests

FROM ${RUNTIME_IMAGE}
WORKDIR /app
ARG MODULE
COPY --from=build /workspace/opentelemetry-demo/${MODULE}/target/${MODULE}-0.0.1-SNAPSHOT.jar application.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/application.jar"]
