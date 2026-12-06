# Adversarial Market-Making Agent

*Yubi Engineering Campus Challenge, Problem 3.* A market-making agent in plain Java 17, plus a simulated exchange that feeds it informed ("toxic") order flow, a test suite, a robustness sweep, a latency harness and an optional replay on real Binance data.

No third-party dependencies. The only thing to pin is the JDK image (`eclipse-temurin:17.0.13_11-jdk`).

## Run it

```bash
docker build -t yubi-mm . && docker run --rm yubi-mm      # or, with JDK 17+ and make:
make run
```

`make run` compiles, runs 29 tests, the benchmark (20 seeds x 3 bots x 2 regimes), a 15-market robustness sweep and the performance harness. It finished in under a minute in Docker on an i7-1360P laptop (limit: 3 minutes). Results go to `results/`.

Other targets: `make test`, `make bench SEEDS=60`, `make sweep`, `make perf`, `make replay` (needs internet).

## The problem in one paragraph

A market maker quotes a bid and an ask and earns the spread. It loses when an informed trader hits its quotes just before the price jumps (adverse selection), and when inventory drifts. This agent has to stay profitable, keep risk bounded and not depend on any hardcoded market level.

## What the agent does

- **Fair value:** microprice (mid leaned toward the thinner side) plus a term for recent signed trade flow.
- **Inventory skew:** Avellaneda-Stoikov reserve price, `r = fair - q*gamma*sigma^2*tau*H`, so it leans against its position.
- **Toxicity layer:** every own fill is marked out 5 steps later. A decaying, capped average of those losses widens the spread and shrinks size. One-sided public flow widens it too.
- **Pause:** a move above about 5.7 sigma in one step stops quoting for 3 steps.
- **Hard limits:** per-side inventory cap (it never quotes a size that could breach it) and a loss limit after which it only posts inventory-reducing quotes. The loss limit stops adding risk; it is not a hard cap on total loss.
- **No assumed price level:** it posts nothing until it has seen a two-sided book. A regression test checks that the same market shifted by any whole number of ticks gives identical PnL.

Details, trade-offs and the AI assistance audit log are in [`SUBMISSION.md`](SUBMISSION.md).

## Results

All numbers are from the run in `results/` (Docker, Java 17.0.13). PnL is in ticks, marked to mid, over 20 seeds of 20,000 steps. The plain bots are the comparison: a fixed-spread quoter and Avellaneda-Stoikov without the toxicity layer.

| Regime | Fixed spread | Plain A-S | Agent (A-S + protection) | Agent worst seed |
|---|---:|---:|---:|---:|
| Baseline | -228 | -1,987 | **+3,075** | +996 |
| Stress | -36,249 | -4,167 | **+11,897** | +8,029 |

- **Tests:** 29 passed, 0 failed. They cover book matching, no double fills, quantity conservation, cap and loss-limit behaviour, determinism, price-level independence and replay fills.
- **Robustness sweep** (15 markets the agent was not tuned on): the agent beats the fixed-spread bot in 12 of 15. It loses in the three where informed flow is absent, stealthy, or only 1 step ahead, because the toxicity layer then costs spread income for nothing. Results are identical at price levels 5,000, 25,000 and 700,000.
- **Performance** (Linux amd64 container, i7-1360P, 16 logical cores, Java 17.0.13): `quote()` p50 104 ns, p99 224 ns, p99.9 1.7 us, max 176 us. End to end 239k steps/s. Order book 5.4M ops/s. `make perf` prints its own environment in `results/perf.txt`.
- **Scaling probe:** finding our own quotes by scanning every resting order grew from 0.34 us at 60 resting orders to 374 us at 60,000. Book submit plus cancel stayed at 0.29 to 1.2 us.

### Real-data replay (optional, honest limits)

Three days of Binance USD-M BTCUSDT `bookTicker` and trades (2024-03-28 to 03-30), first 4 hours each, 1 s steps, 2 bps fee assumed. Day 1 was used to tune; days 2 and 3 are held out and the only fair evidence.

| Day | Fixed spread (gross) | Plain A-S (gross) | Agent (gross) | Agent (net of fee) |
|---|---:|---:|---:|---:|
| 03-28 (tuned) | -1,020 | -311 | +39.4 | -84.0 |
| 03-29 (held out) | -475 | -69 | +10.6 | -41.6 |
| 03-30 (held out) | -418 | -104 | -1.2 | -54.0 |

USDT; the fixed-spread column is FixedSpread(1). After the assumed fee every bot is negative, so **no real-data profitability is claimed**. The agent trades 6 to 7 times less than plain A-S with about the same adverse-fill share (65 to 76 percent against 68 to 76 percent). The replay uses 1 s steps, does not react to our orders, and ignores funding, latency and queue cancellations ahead of us.

The data is not stored in this repository (`data/` is git-ignored); `make replay` downloads about 20 MB from data.binance.vision (Binance USD-M futures data, CC BY-NC-SA 4.0, non-commercial, attribution to Binance Vision; Binance is not affiliated with this project).

## Layout

```
src/main/java/mm/   order book, simulator, strategies, replay, sweep, perf harness
tests/java/mm/      Tests.java (unit, edge-case, invariant and benchmark tests)
results/            output of the last run (summary.csv, robustness.txt, perf.txt, replay.txt, charts)
Dockerfile          pinned Temurin 17.0.13 image, CMD runs make run
Makefile            build, test, bench, sweep, perf, replay targets
SUBMISSION.md       technical write-up
```

## How it works

1. `Simulator` keeps a hidden fundamental value (random walk plus rare jumps). Background liquidity providers quote around it, noise traders send random market orders, and an informed trader sees each jump 3 steps early and trades in its direction. That informed flow is the toxic flow.
2. Each step the strategy sees only public data (`MarketView`: best bid and ask, sizes, own inventory and cash, public signed flow) and returns a `Quote`. The simulator cancels old quotes, posts new ones in `OrderBook` (price-time priority), then the flow arrives and matches.
3. `Main` runs every strategy on the same seeds and writes `summary.csv` and charts. `results/pnl.png` shows one seed only, where the naive bot can look ahead by luck while carrying large inventory, so judge by `summary.csv`.

## Using a different venue

The agent is the `Strategy` interface (`quote(MarketView)`, `onFill(...)`). For a different feed (socket, REST, FIX), write an adapter that builds a `MarketView` and sends back the `Quote`; the strategy classes do not change. The tournament protocol was not specified in the guidelines, so no adapter is included.

## Tuning

`java -cp build mm.Tune 220` runs a random search on train seeds (20000+) and evaluates on held-out seeds (30000+). Replay tuning: `java -cp build mm.Replay data 0.0 tune` (day 1 only).
