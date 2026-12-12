# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk-noble@sha256:43151467884a80872f6b3683c08969a8d07188ce3d0c357da52bb7e931c350c1 AS build
RUN set -eu; \
    maven_path=org/apache/maven/apache-maven/3.9.16/apache-maven-3.9.16-bin.tar.gz; \
    for url in "https://repo.maven.apache.org/maven2/$maven_path" \
        "https://maven-central.storage-download.googleapis.com/maven2/$maven_path" \
        https://archive.apache.org/dist/maven/maven-3/3.9.16/binaries/apache-maven-3.9.16-bin.tar.gz; do \
        if wget --quiet --tries=2 --timeout=15 "$url" -O /tmp/maven.tar.gz && \
            printf '%s  %s\n' 831a8591fe20c8243b1dbe7d71e3244f31d1665b0804b2e825e38cbbe5ce0cafb8338851f90780735568773e0a6cd07bbec107cda0b896b008b861075358b6f6 /tmp/maven.tar.gz | sha512sum -c -; then \
            mkdir -p /opt/maven; \
            tar -xzf /tmp/maven.tar.gz --strip-components=1 -C /opt/maven; \
            rm /tmp/maven.tar.gz; \
            exit 0; \
        fi; \
    done; \
    exit 1
WORKDIR /build
COPY pom.xml ./
COPY src/main src/main
RUN --mount=type=cache,target=/root/.m2 /opt/maven/bin/mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70
RUN apk upgrade --no-cache
WORKDIR /app
COPY --from=build /build/target/warehouseos-0.1.0-SNAPSHOT.jar ./warehouseos.jar
USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=4s --start-period=45s --retries=5 \
    CMD wget -q -O /dev/null http://127.0.0.1:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/warehouseos.jar"]
