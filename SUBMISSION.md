# Problem 3 - Adversarial Market-Making Agent

Candidate Name: Ishita Singh

Institution & Roll Identifier: VIT Chennai | 23BCE1955

GitHub Repository Link: https://github.com/Ishita-Singh-12/yubi-track3-market-maker

Target Commit Hash: f7fdc831189c8b4111d811a6f68ffc4d01582698 (code; later commits change docs only)


## 1. Problem Definition
Quote continuously and earn the spread without losing to inventory drift or to informed traders who act just before a price move (adverse selection).

## 2. Solution Approach with use case
Use case: a harness calls the agent each step and posts its quote.
1. `make run` builds a simulated exchange: order book, matching engine, noise traders, and an informed trader who sees each jump 3 steps early.
2. Each step the agent sees the book top, own inventory and the public tape, and returns bid, ask and sizes.
3. It is compared with a fixed-spread bot and plain Avellaneda-Stoikov (A-S) on unseen seeds, a stress regime, 15 shifted markets and a replay.

Trade-offs: widening when toxic means fewer fills but smaller losses; pausing gives up spread income; the cap costs edge but bounds risk.

## 3. User Interface
Command line; `make run` writes `results/`.

## 4. System Architecture and Technical Approach
- Integer ticks. Book: two `TreeMap<price, ArrayDeque<Order>>` (sparse levels, FIFO per level) plus a `HashMap` for O(1) cancel.
- Fair value: size-weighted microprice plus `beta * signedFlow`.
- A-S: reserve `r = fair - q*gamma*sigma^2*tau*H`; half spread `0.5*(gamma*sigma^2*tau*H + (2/gamma)*ln(1+gamma/k))`; EWMA sigma.
- Toxicity: each fill is marked out 5 steps later; a decaying, capped EWMA widens the spread and shrinks size; one-sided tape widens it too. A move over 5.7 sigma pauses quoting 3 steps.
- Risk: per-side inventory cap; past a loss limit only inventory-reducing quotes (not a hard loss cap); post-only.

## 5. Invariants, Concurrency and Edge Conditions
Checked every step of every run: book never crossed; |inventory| within cap; inventory and cash reconcile; no self trade; no overfill. No price level is assumed: PnL is identical when the market is shifted to 5,000, 25,000 or 700,000 ticks. Edge cases tested: empty book, no quote before a book, zero quantity, double cancel, FIFO, partial fills. Single-threaded, deterministic per seed. 29 tests.

## 6. Empirical Benchmarks
20 unseen seeds x 20,000 steps, PnL in ticks marked to mid, mean +- 1 s.e. (worst seed).

- baseline: fixed -228 +- 1017 (-7581); A-S plain -1987 +- 266 (-3884); A-S + protection 3075 +- 203 (996)
- stress: fixed -36249 +- 2176 (-56838); A-S plain -4167 +- 47 (-4885); A-S + protection 11897 +- 473 (8029)

Robustness (`make sweep`, 15 untuned markets): the agent beats the fixed bot in 12; it loses when informed flow is absent, stealthy or 1 step ahead.

Performance (`make perf`, Docker, my laptop; env: java 17.0.13 OpenJDK 64-Bit Server VM, Linux amd64, i7-1360P, 16 logical cores, max heap 1948 MB): `quote()` p50 104 ns, p99 224 ns, p99.9 1.7 us, max 176 us; end-to-end 239k steps/s; book 5.4M ops/s.

Real replay (Binance BTCUSDT futures, 3 days x 4 h, 1 s steps, non-reactive): day 1 tuned, days 2-3 held out and the only fair evidence. Agent gross +39.4 (tuned), +10.6, -1.2 USDT (held out); fixed spread -418 to -1,020. With a 2 bps fee every bot is negative. The agent trades 6-7x less than plain A-S with about the same adverse-fill share (65-76% vs 68-76%), so the gain is mostly lower exposure.

## 7. Trade-off Analysis and Scalability Limits
Measured bottleneck: scanning all resting orders to find our quotes grew from 0.34 us at 60 resting orders to 374 us at 60,000 while TreeMap submit plus cancel grew only from 0.29 to 1.2 us; fixed by tracking own ids. At 10x the likely next limits are GC pauses and one thread (not measured); remedy: object pools, one thread per symbol.

## 8. AI Assistance Audit Log
Tools: Instinct's AI agent (an LLM coding assistant) produced the first code, tests and write-up; Claude (claude.ai chat) reviewed and patched it. No other AI tools were used. Everything was checked by running the code. Mistakes caught and fixed:
1. The first Avellaneda-Stoikov skew had hidden scale constants (a stray multiply by 100 and divide by 10). Checking the formula against the paper exposed them; now an explicit `horizon`.
2. The first adverse-selection metric compared fills with the pre-jump value, so it was positive and proved nothing; replaced by markout (price move 5 steps after each fill), with a test.
3. On real Binance data, toxicity updated only when we got filled, so after a bad run the bot quoted too wide to fill again; decay and a cap fixed it.
4. Hardcoded start price 10,000 (found in review): at other price levels the first move blew up the variance estimate (losses to -100k ticks); fixed by seeding from the first observed book, with a shift-invariance test.
