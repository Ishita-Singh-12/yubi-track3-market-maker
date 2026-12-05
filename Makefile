JAVAC ?= javac
JAVA  ?= java
SEEDS ?= 20
# Java 17 is the supported version (same as the Dockerfile); --release makes javac reject anything newer.
RELEASE ?= 17

.PHONY: run build test bench sweep perf clean replay

# One command: compile, run all tests, run the benchmark, the robustness sweep and the perf harness (about 1 minute).
run: build test bench sweep perf

build:
	rm -rf build && mkdir -p build
	$(JAVAC) --release $(RELEASE) -Xlint:all -d build $$(find src tests -name '*.java')

test: build
	$(JAVA) -cp build mm.Tests

bench: build
	$(JAVA) -cp build mm.Main $(SEEDS) results

# Out-of-sample robustness: price level, informed-flow strength, volatility, jump size, book depth.
sweep: build
	$(JAVA) -cp build mm.Sweep results

# Latency percentiles of quote(), end-to-end throughput, order book ops/s, scalability probe; prints its environment.
perf: build
	$(JAVA) -cp build mm.Perf results

clean:
	rm -rf build

# Optional: replay on real Binance USD-M BTCUSDT data (downloads ~20 MB, needs internet, data is NOT in the repo).
replay: build
	for d in 2024-03-28 2024-03-29 2024-03-30; do $(JAVA) -cp build mm.Fetch BTCUSDT $$d 240 data; done
	$(JAVA) -cp build mm.Replay data 0.0002 | tee results/replay.txt
