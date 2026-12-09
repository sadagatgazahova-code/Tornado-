FROM rust:1.83-slim-bookworm AS builder
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends pkg-config && rm -rf /var/lib/apt/lists/*
COPY Cargo.toml ./
COPY src ./src
RUN cargo build --release

FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates && rm -rf /var/lib/apt/lists/*
COPY --from=builder /app/target/release/magflow-server /usr/local/bin/magflow-server
VOLUME ["/downloads"]
EXPOSE 8080/tcp 6881/tcp 6881/udp
ENV MAGFLOW_BIND=0.0.0.0:8080
ENV MAGFLOW_DOWNLOAD_DIR=/downloads
ENV MAGFLOW_BT_PORT=6881
ENTRYPOINT ["magflow-server", "serve"]
