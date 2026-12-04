ARG MAVEN_IMAGE=maven:3.9.11-eclipse-temurin-25
ARG RUNTIME_IMAGE=eclipse-temurin:25-jre-alpine

FROM ${MAVEN_IMAGE} AS build
WORKDIR /workspace
COPY tcs-v2/ tcs-v2/
ARG MODULE
RUN --mount=type=cache,target=/root/.m2 test -n "${MODULE}" \
    && mvn -f tcs-v2/pom.xml -pl "${MODULE}" -am package -DskipTests

FROM ${RUNTIME_IMAGE}
WORKDIR /app
ARG MODULE
COPY --from=build /workspace/tcs-v2/${MODULE}/target/${MODULE}-0.1.0-SNAPSHOT-exec.jar application.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/application.jar"]
