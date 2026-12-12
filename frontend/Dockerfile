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
    go get github.com/caddyserver/caddy/v2@v2.11.9 github.com/klauspost/compress@v1.20.2 golang.org/x/net@v0.62.0 && \
    go mod tidy && go mod verify && go build -trimpath -o /compiled/caddy .

FROM caddy:2.11.9-alpine@sha256:003a97808e781aa9f7e75cc2f43d34d461099031faf5e20faefb9f61126836f0
RUN apk upgrade --no-cache
COPY --from=caddy /compiled/caddy /usr/bin/caddy
COPY Caddyfile /etc/caddy/Caddyfile
COPY --from=build /build/dist /srv
RUN mkdir -p /data/caddy /config/caddy && chown -R 10001:10001 /data /config
USER 10001:10001
