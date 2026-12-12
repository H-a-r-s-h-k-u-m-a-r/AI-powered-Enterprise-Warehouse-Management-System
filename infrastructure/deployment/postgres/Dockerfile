FROM golang:1.27.5-alpine3.24@sha256:73ccbb50bd7aee45389a12248d61e76f144a841429551fd6208201b535b09868 AS privilege-helper
RUN CGO_ENABLED=0 GOTOOLCHAIN=local GOBIN=/out go install -trimpath github.com/tianon/gosu@v0.0.0-20261025094355-29b939aa5bd4

FROM postgres:18.7-alpine3.24@sha256:ac1095d3d8f13389d89c7e136adc59e9052b550bb5be1cd5f32348e81502a35a
RUN apk upgrade --no-cache
COPY --from=privilege-helper /out/gosu /usr/local/bin/gosu
