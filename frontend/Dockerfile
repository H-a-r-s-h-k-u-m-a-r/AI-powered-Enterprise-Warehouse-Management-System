# syntax=docker/dockerfile:1
FROM node:22.22.2-bookworm-slim@sha256:9f6d5975c7dca860947d3915877f85607946403fc55349f39b4bc3688448bb6e AS build
WORKDIR /build
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
ENV VITE_WAREHOUSE_OIDC_URL=same-origin VITE_WAREHOUSE_OIDC_REALM=warehouseos VITE_WAREHOUSE_OIDC_CLIENT=warehouseos-web
RUN npm run build

FROM golang:1.27.5-alpine3.24@sha256:73ccbb50bd7aee45389a12248d61e76f144a841429551fd6208201b535b09868 AS caddy
ENV GOTOOLCHAIN=local CGO_ENABLED=0
WORKDIR /source
COPY <<'GO' main.go
package main

import (
    caddycmd "github.com/caddyserver/caddy/v2/cmd"
    _ "github.com/caddyserver/caddy/v2/modules/standard"
)

func main() { caddycmd.Main() }
GO
RUN --mount=type=cache,target=/go/pkg/mod go mod init warehouseos.local/caddy && \
    go get github.com/caddyserver/caddy/v2@v2.11.9 \
        github.com/smallstep/certificates@v0.30.3-0.20261105213751-6d5a251fbe01 \
        go.step.sm/crypto@v0.92.0 github.com/go-jose/go-jose/v4@v4.1.9 \
        github.com/klauspost/compress@v1.20.3 golang.org/x/net@v0.64.0 && \
    go mod tidy && go mod verify && go build -trimpath -o /compiled/caddy . && \
    go version -m /compiled/caddy > /tmp/caddy-modules && \
    ! grep -F 'github.com/go-jose/go-jose/v3' /tmp/caddy-modules

FROM alpine:3.24.4@sha256:f59abe656b692d901e184be3445e084786602108599d2a51d229c0f5a48c71bf
RUN apk upgrade --no-cache && apk add --no-cache ca-certificates
ENV XDG_CONFIG_HOME=/config XDG_DATA_HOME=/data
COPY --from=caddy /compiled/caddy /usr/bin/caddy
COPY Caddyfile /etc/caddy/Caddyfile
COPY --from=build /build/dist /srv
RUN mkdir -p /data/caddy /config/caddy && chown -R 10001:10001 /data /config
USER 10001:10001
EXPOSE 80 443 443/udp
CMD ["caddy", "run", "--config", "/etc/caddy/Caddyfile", "--adapter", "caddyfile"]
