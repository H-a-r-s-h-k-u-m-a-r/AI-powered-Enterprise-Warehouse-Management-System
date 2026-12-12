# syntax=docker/dockerfile:1
FROM quay.io/keycloak/keycloak:26.8.2@sha256:b12c63c23040beff917078db3d32acfefae21383dc96362cd4b47dd7a9e3ec43 AS upstream

FROM alpine:3.24.4@sha256:f59abe656b692d901e184be3445e084786602108599d2a51d229c0f5a48c71bf AS artifacts
RUN apk add --no-cache curl
RUN set -eu; \
    artifact=com/google/guava/guava/33.7.2-jre/guava-33.7.2-jre.jar; \
    for mirror in https://repo.maven.apache.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do \
        if curl --fail --silent --show-error --location --retry 2 --connect-timeout 10 --max-time 45 \
            "$mirror/$artifact" --output /tmp/guava.jar && \
            printf '%s  %s\n' b530942257fb935f8b2cfaa5f8eb5bd59c555fd8e8d01b8ce98912e077ea606c /tmp/guava.jar | sha256sum -c -; then \
            exit 0; \
        fi; \
    done; \
    exit 1

# Temurin 21.0.13.1+2 ships the updated Java CA trust store.
FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime
RUN apk upgrade --no-cache && apk add --no-cache bash && \
    addgroup -g 1000 keycloak && adduser -D -u 1000 -G keycloak -h /opt/keycloak keycloak
ENV KC_DB=postgres KC_HEALTH_ENABLED=true KC_METRICS_ENABLED=true

FROM runtime AS build
COPY --from=upstream --chown=1000:1000 /opt/keycloak /opt/keycloak
COPY --from=artifacts --chmod=0444 /tmp/guava.jar /tmp/guava-33.7.2-jre.jar
USER 1000:1000
# Preserve the distribution's indexed JAR path while replacing its contents.
RUN set -eu; \
    bundled=/opt/keycloak/lib/lib/main/com.google.guava.guava-33.6.0-jre.jar; \
    test -f "$bundled"; \
    cp /tmp/guava-33.7.2-jre.jar "$bundled"; \
    /opt/keycloak/bin/kc.sh build

FROM runtime
WORKDIR /opt/keycloak
COPY --from=build --chown=1000:1000 /opt/keycloak /opt/keycloak
COPY infrastructure/keycloak/themes/warehouseos /opt/keycloak/themes/warehouseos
COPY frontend/public/fonts/inter.woff2 frontend/public/fonts/Inter-OFL.txt /opt/keycloak/themes/warehouseos/login/resources/fonts/
USER 1000:1000
EXPOSE 8080 9000
ENTRYPOINT ["/opt/keycloak/bin/kc.sh"]
