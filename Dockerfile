# Pinned JDK image (Java 17, same version the README and Makefile state). No third-party dependencies, nothing to lock.
FROM eclipse-temurin:17.0.13_11-jdk
RUN apt-get update && apt-get install -y --no-install-recommends make && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY . .
# One command: `make run` compiles, runs all tests, the benchmark, the robustness sweep and the perf harness (about 1 minute).
CMD ["make", "run"]
