FROM maven:3.9.12-eclipse-temurin-25 AS build
WORKDIR /build
COPY pom.xml .
COPY src/main ./src/main
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -Dmaven.compiler.proc=full \
    -DincludeScope=runtime compile dependency:copy-dependencies

FROM eclipse-temurin:25-jre-noble
COPY --from=build /build/target/classes /app/classes
COPY --from=build /build/target/dependency /app/lib
COPY application.yaml /app/application.yaml
ENV SPRING_CONFIG_ADDITIONAL_LOCATION=file:/app/application.yaml

WORKDIR /workspace
ENTRYPOINT ["java", "-cp", "/app/classes:/app/lib/*", "io.github.makimma.Main"]
