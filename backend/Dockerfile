# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk-noble@sha256:43151467884a80872f6b3683c08969a8d07188ce3d0c357da52bb7e931c350c1 AS build
WORKDIR /build
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY src/main src/main
RUN --mount=type=cache,target=/root/.m2 set -eu; \
    for repository in '' https://maven-central.storage-download.googleapis.com/maven2 https://repo1.maven.org/maven2; do \
        if MVNW_REPOURL="$repository" timeout 45s sh ./mvnw -B -ntp --version; then \
            MVNW_REPOURL="$repository" sh ./mvnw -B -ntp -DskipTests package; \
            exit 0; \
        fi; \
    done; \
    exit 1

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70
RUN apk upgrade --no-cache
WORKDIR /app
COPY --from=build /build/target/warehouseos-0.1.0-SNAPSHOT.jar ./warehouseos.jar
USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=4s --start-period=45s --retries=5 \
    CMD wget -q -O /dev/null http://127.0.0.1:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/warehouseos.jar"]
