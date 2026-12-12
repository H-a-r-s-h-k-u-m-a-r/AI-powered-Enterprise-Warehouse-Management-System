FROM quay.io/keycloak/keycloak:26.8.2@sha256:b12c63c23040beff917078db3d32acfefae21383dc96362cd4b47dd7a9e3ec43 AS build
ENV KC_DB=postgres KC_HEALTH_ENABLED=true KC_METRICS_ENABLED=true
RUN /opt/keycloak/bin/kc.sh build

FROM quay.io/keycloak/keycloak:26.8.2@sha256:b12c63c23040beff917078db3d32acfefae21383dc96362cd4b47dd7a9e3ec43
COPY --from=build /opt/keycloak /opt/keycloak
COPY infrastructure/keycloak/themes/warehouseos /opt/keycloak/themes/warehouseos
COPY frontend/public/fonts/inter.woff2 frontend/public/fonts/Inter-OFL.txt /opt/keycloak/themes/warehouseos/login/resources/fonts/
ENV KC_DB=postgres KC_HEALTH_ENABLED=true KC_METRICS_ENABLED=true
