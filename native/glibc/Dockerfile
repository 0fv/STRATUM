FROM debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0
RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential bison gawk python3 jq patch xz-utils systemtap-sdt-dev file && \
    rm -rf /var/lib/apt/lists/*
WORKDIR /build
