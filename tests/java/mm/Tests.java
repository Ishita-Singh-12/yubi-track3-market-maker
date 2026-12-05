package mm;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

/** Dependency-free test runner. Exit code 1 if any test fails. */
public final class Tests {
    private static int passed = 0, failed = 0;

    interface T { void run() throws Exception; }

    static void test(String name, T t) {
        try { t.run(); passed++; System.out.println("PASS  " + name); }
        catch (Throwable e) { failed++; System.out.println("FAIL  " + name + " -> " + e); }
    }

    static void check(boolean c, String msg) { if (!c) throw new AssertionError(msg); }

    static Order lim(long id, Side s, long px, int q, int owner) { return new Order(id, s, px, q, owner, false, 0); }
    static Order mkt(long id, Side s, int q, int owner) {
        return new Order(id, s, s == Side.BUY ? Long.MAX_VALUE : 0, q, owner, true, 0);
    }

    static MarketView view(long step, long bb, long ba, int bs, int as, int inv, double cash, double flow) {
        return new MarketView(step, 1000, bb, ba, bs, as, bs, as, inv, cash, flow);
    }

    public static void main(String[] a) {
        // ---------- matching engine: unit tests ----------
        test("book: price priority, best bid/ask", () -> {
            OrderBook b = new OrderBook();
            b.submit(lim(1, Side.BUY, 99, 5, 0)); b.submit(lim(2, Side.BUY, 100, 5, 0));
            b.submit(lim(3, Side.SELL, 103, 5, 0)); b.submit(lim(4, Side.SELL, 102, 5, 0));
            check(b.bestBid() == 100 && b.bestAsk() == 102, "best prices");
            check(!b.isCrossed(), "not crossed");
        });
        test("book: time priority within a level", () -> {
            OrderBook b = new OrderBook();
            b.submit(lim(1, Side.SELL, 101, 3, 0)); b.submit(lim(2, Side.SELL, 101, 3, 1));
            List<Trade> t = b.submit(mkt(3, Side.BUY, 4, 2));
            check(t.size() == 2 && t.get(0).makerOrderId == 1 && t.get(0).qty == 3 && t.get(1).makerOrderId == 2 && t.get(1).qty == 1, "fifo");
        });
        test("book: trades execute at the resting (maker) price", () -> {
            OrderBook b = new OrderBook();
            b.submit(lim(1, Side.SELL, 101, 5, 0));
            List<Trade> t = b.submit(lim(2, Side.BUY, 105, 2, 1));
            check(t.size() == 1 && t.get(0).price == 101, "maker price");
            check(b.askSize() == 3 && b.bestBid() == -1, "remainder and no resting bid");
        });
        test("book: partial fill rests remainder of a limit order", () -> {
            OrderBook b = new OrderBook();
            b.submit(lim(1, Side.SELL, 101, 2, 0));
            b.submit(lim(2, Side.BUY, 101, 5, 1));
            check(b.bestBid() == 101 && b.bidSize() == 3 && b.bestAsk() == -1, "rests 3");
        });
        test("book: IOC never rests", () -> {
            OrderBook b = new OrderBook();
            b.submit(lim(1, Side.SELL, 101, 2, 0));
            b.submit(mkt(2, Side.BUY, 10, 2));
            check(b.orderCount() == 0, "empty");
        });
        test("book: market order on empty side does nothing", () -> {
            OrderBook b = new OrderBook();
            check(b.submit(mkt(1, Side.SELL, 5, 2)).isEmpty() && b.orderCount() == 0, "no trade");
        });
        test("book: cancel removes order, double cancel is a no-op", () -> {
            OrderBook b = new OrderBook();
            b.submit(lim(1, Side.BUY, 99, 5, 0));
            check(b.cancel(1) && !b.cancel(1) && b.bestBid() == -1, "cancel");
        });
        test("book: cancelled order cannot be filled", () -> {
            OrderBook b = new OrderBook();
            b.submit(lim(1, Side.SELL, 101, 5, 0)); b.cancel(1);
            check(b.submit(mkt(2, Side.BUY, 5, 2)).isEmpty(), "no fill after cancel");
        });
        test("book: zero or negative quantity is rejected", () -> {
            boolean threw = false;
            try { lim(1, Side.BUY, 99, 0, 0); } catch (IllegalArgumentException e) { threw = true; }
            check(threw, "rejects qty 0");
        });
        test("engine invariant: random order flow never crosses the book, never double fills, conserves quantity", () -> {
            for (long seed = 0; seed < 20; seed++) {
                Random r = new Random(seed);
                OrderBook b = new OrderBook();
                Map<Long, Integer> size = new HashMap<>(), filled = new HashMap<>();
                long id = 1;
                for (int i = 0; i < 3000; i++) {
                    Side s = r.nextBoolean() ? Side.BUY : Side.SELL;
                    int q = 1 + r.nextInt(6);
                    Order o;
                    int kind = r.nextInt(10);
                    if (kind < 2) o = mkt(id++, s, q, 2);
                    else o = lim(id++, s, 100 + r.nextInt(11) - 5, q, 0);
                    size.put(o.id, q);
                    for (Trade t : b.submit(o)) {
                        check(t.qty > 0, "positive fill");
                        filled.merge(t.makerOrderId, t.qty, Integer::sum);
                        filled.merge(t.takerOrderId, t.qty, Integer::sum);
                    }
                    check(!b.isCrossed(), "crossed");
                    if (r.nextInt(5) == 0) b.cancel(1 + r.nextInt((int) id));
                }
                for (Map.Entry<Long, Integer> e : filled.entrySet())
                    check(e.getValue() <= size.get(e.getKey()), "order " + e.getKey() + " overfilled");
            }
        });

        // ---------- strategy: unit and edge tests ----------
        test("strategy: quotes never cross, bid < ask, across random states", () -> {
            Random r = new Random(7);
            AvellanedaStoikovStrategy s = new AvellanedaStoikovStrategy(new AvellanedaStoikovStrategy.Params());
            for (int i = 0; i < 5000; i++) {
                long bb = 9990 + r.nextInt(10), ba = bb + 1 + r.nextInt(6);
                Quote q = s.quote(view(i % 1000, bb, ba, 1 + r.nextInt(100), 1 + r.nextInt(100), r.nextInt(101) - 50, 0, r.nextGaussian() * 3));
                if (q.bidSize > 0 && q.askSize > 0) check(q.bid < q.ask, "crossed " + q.bid + "/" + q.ask);
                if (q.bidSize > 0) check(q.bid < ba, "bid crosses book");
                if (q.askSize > 0) check(q.ask > bb, "ask crosses book");
            }
        });
        test("strategy: inventory skew moves quotes down when long, up when short", () -> {
            AvellanedaStoikovStrategy.Params p = new AvellanedaStoikovStrategy.Params();
            Quote flat = new AvellanedaStoikovStrategy(p).quote(view(10, 9999, 10001, 50, 50, 0, 0, 0));
            Quote lng = new AvellanedaStoikovStrategy(p).quote(view(10, 9999, 10001, 50, 50, 40, 0, 0));
            Quote sht = new AvellanedaStoikovStrategy(p).quote(view(10, 9999, 10001, 50, 50, -40, 0, 0));
            check(lng.bid <= flat.bid && lng.ask <= flat.ask && lng.bid < flat.bid + 1, "long skews down");
            check(sht.bid >= flat.bid && sht.ask >= flat.ask, "short skews up");
            check(lng.ask - lng.bid >= 1, "positive width");
        });
        test("strategy: hard inventory cap removes the side that would breach it", () -> {
            AvellanedaStoikovStrategy.Params p = new AvellanedaStoikovStrategy.Params();
            p.inventoryCap = 20;
            AvellanedaStoikovStrategy s = new AvellanedaStoikovStrategy(p);
            Quote q = s.quote(view(10, 9999, 10001, 50, 50, 20, 0, 0));
            check(q.bidSize == 0 && q.askSize > 0, "no bid at +cap");
            q = s.quote(view(11, 9999, 10001, 50, 50, -20, 0, 0));
            check(q.askSize == 0 && q.bidSize > 0, "no ask at -cap");
            q = s.quote(view(12, 9999, 10001, 50, 50, 18, 0, 0));
            check(q.bidSize <= 2, "bid size trimmed to remaining room: " + q.bidSize);
        });
        test("strategy: loss limit stops adding risk", () -> {
            AvellanedaStoikovStrategy.Params p = new AvellanedaStoikovStrategy.Params();
            p.lossLimit = 100;
            AvellanedaStoikovStrategy s = new AvellanedaStoikovStrategy(p);
            Quote q = s.quote(view(10, 9999, 10001, 50, 50, 10, -105000, 0));
            check(s.halted() && q.bidSize == 0, "no more buying while long past loss limit");
            q = s.quote(view(11, 9999, 10001, 50, 50, 0, -5000, 0));
            check(q.bidSize == 0 && q.askSize == 0, "flat and halted: no quotes");
        });
        test("strategy: toxic flow widens the spread and shifts fair in flow direction", () -> {
            AvellanedaStoikovStrategy.Params p = new AvellanedaStoikovStrategy.Params();
            Quote calm = new AvellanedaStoikovStrategy(p).quote(view(10, 9999, 10001, 50, 50, 0, 0, 0));
            Quote hot = new AvellanedaStoikovStrategy(p).quote(view(10, 9999, 10001, 50, 50, 0, 0, 4.0));
            check(hot.ask - hot.bid > calm.ask - calm.bid, "wider under heavy one-sided flow");
            check(hot.bid >= calm.bid && hot.ask > calm.ask, "shifted up with buy flow");
        });
        test("strategy: adverse markout on own fills raises toxicity", () -> {
            AvellanedaStoikovStrategy.Params p = new AvellanedaStoikovStrategy.Params();
            AvellanedaStoikovStrategy s = new AvellanedaStoikovStrategy(p);
            s.quote(view(0, 9999, 10001, 50, 50, 0, 0, 0));
            for (int i = 0; i < 10; i++) s.onFill(Side.SELL, 10001, 1, i);
            for (long t = 1; t < 30; t++) s.quote(view(t, 10009, 10011, 50, 50, -10, 0, 0));
            check(s.toxicity() > 1.0, "toxicity " + s.toxicity());
        });
        test("strategy: never quotes blind; an empty book after a seen mid falls back to that mid", () -> {
            AvellanedaStoikovStrategy s = new AvellanedaStoikovStrategy(new AvellanedaStoikovStrategy.Params());
            Quote blind = s.quote(view(0, -1, -1, 0, 0, 0, 0, 0));
            check(blind.bidSize == 0 && blind.askSize == 0, "no quote before any two-sided book was seen");
            s.quote(view(1, 9999, 10001, 50, 50, 0, 0, 0));
            Quote q = s.quote(view(2, -1, -1, 0, 0, 0, 0, 0));
            check(q.bid < q.ask && q.bidSize > 0 && q.askSize > 0, "valid quote on empty book after a mid was seen");
            FixedSpreadStrategy f = new FixedSpreadStrategy(1, 5, 60);
            Quote fb = f.quote(view(0, -1, -1, 0, 0, 0, 0, 0));
            check(fb.bidSize == 0 && fb.askSize == 0, "fixed spread does not quote blind either");
            f.quote(view(1, 9999, 10001, 50, 50, 0, 0, 0));
            Quote fq = f.quote(view(2, -1, -1, 0, 0, 0, 0, 0));
            check(fq.bid < fq.ask && fq.bidSize > 0, "fixed spread valid after a mid was seen");
        });
        test("strategy: a one-step jump triggers a pause on at least one side", () -> {
            AvellanedaStoikovStrategy s = new AvellanedaStoikovStrategy(new AvellanedaStoikovStrategy.Params());
            for (int i = 0; i < 50; i++) s.quote(view(i, 9999, 10001, 50, 50, 0, 0, 0));
            Quote q = s.quote(view(50, 10019, 10021, 50, 50, 0, 0, 0));
            check(q.bidSize == 0 || q.askSize == 0, "paused after 20 tick move");
        });

        // ---------- full simulation: invariants, determinism, benchmark ----------
        test("simulation invariants hold for every strategy, 30 seeds, baseline and stress regimes", () -> {
            SimConfig base = new SimConfig(); base.steps = 6000;
            for (SimConfig cfg : new SimConfig[]{base, base.stressed()}) {
                Simulator sim = new Simulator(cfg, true, Main.CAP);
                for (Supplier<Strategy> sup : strategies())
                    for (long seed = 500; seed < 530; seed++) sim.run(sup.get(), seed); // throws on any violation
            }
        });
        test("simulation is deterministic for a given seed", () -> {
            SimConfig cfg = new SimConfig(); cfg.steps = 3000;
            Simulator sim = new Simulator(cfg, true, Main.CAP);
            SimResult x = sim.run(Main.full().get(), 42), y = sim.run(Main.full().get(), 42);
            check(x.finalPnl == y.finalPnl && x.fills == y.fills, "same seed, same result");
        });
        test("generalisation: results do not depend on the absolute price level (no hardcoded price)", () -> {
            // The same market, shifted by a whole number of ticks, must give the same strategy PnL path.
            // 700000 ticks is the scale of BTC at 0.1 USDT per tick, as in the real-data replay.
            for (Supplier<Strategy> sup : strategies()) {
                for (long seed = 11; seed < 14; seed++) {
                    double ref = Double.NaN; int refInv = 0;
                    for (double start : new double[]{10000, 5000, 25000, 700000}) {
                        SimConfig c = new SimConfig(); c.steps = 3000; c.startPrice = start;
                        SimResult r = new Simulator(c, true, Main.CAP).run(sup.get(), seed);
                        if (Double.isNaN(ref)) { ref = r.finalPnl; refInv = r.inventory[r.steps - 1]; }
                        check(Math.abs(r.finalPnl - ref) < 1e-6 && r.inventory[r.steps - 1] == refInv,
                                r.strategy + " seed " + seed + " start " + start + ": pnl " + r.finalPnl + " vs " + ref);
                    }
                }
            }
        });
        test("benchmark: protected A-S beats the naive fixed-spread bot under toxic flow (out-of-sample seeds)", () -> {
            for (SimConfig cfg : new SimConfig[]{new SimConfig(), new SimConfig().stressed()}) {
                Simulator sim = new Simulator(cfg, true, Main.CAP);
                double fx = 0, pr = 0, fxDd = 0, prDd = 0;
                int n = 40;
                for (long seed = 9000; seed < 9000 + n; seed++) {
                    SimResult f = sim.run(Main.fixed().get(), seed), p = sim.run(Main.full().get(), seed);
                    fx += f.finalPnl; pr += p.finalPnl; fxDd += f.maxDrawdown; prDd += p.maxDrawdown;
                }
                check(pr / n > fx / n, "mean pnl protected " + pr / n + " vs fixed " + fx / n);
                check(prDd / n < fxDd / n, "drawdown protected " + prDd / n + " vs fixed " + fxDd / n);
                check(pr / n > 0, "protected bot is profitable on average: " + pr / n);
            }
        });
        test("benchmark: protection reduces the markout loss on informed fills (price move after fill, per unit)", () -> {
            for (SimConfig cfg : new SimConfig[]{new SimConfig(), new SimConfig().stressed()}) {
                Simulator sim = new Simulator(cfg, true, Main.CAP);
                double plain = 0, prot = 0, fixed = 0; int n = 30;
                for (long seed = 7000; seed < 7000 + n; seed++) {
                    plain += sim.run(Main.asOnly().get(), seed).informedMarkoutPerUnit();
                    prot += sim.run(Main.full().get(), seed).informedMarkoutPerUnit();
                    fixed += sim.run(Main.fixed().get(), seed).informedMarkoutPerUnit();
                }
                check(prot / n > plain / n, "markout protected " + prot / n + " vs plain A-S " + plain / n);
                check(prot / n > fixed / n, "markout protected " + prot / n + " vs fixed " + fixed / n);
                check(plain / n < 0, "informed fills really are adverse for the unprotected bot: " + plain / n);
            }
        });

        // ---------- replay fill model (synthetic mini day, no external data needed) ----------
        test("replay: trade strictly through our bid fills us at our price", () -> {
            Replay.Day d = miniDay(3, 1000, 1001, 100, 100);
            d.trades[0].add(new long[]{10, 998, 5, -1});
            Replay.Result r = Replay.run(d, new FixedQuote(999, 1003, 4, 0), 100, 0);
            check(r.fills == 1 && r.finalInvLots == 4, "filled 4 lots, got inv " + r.finalInvLots);
        });
        test("replay: trade at our price only fills after the queue ahead is consumed", () -> {
            Replay.Day d = miniDay(3, 1000, 1001, 10, 10);
            d.trades[0].add(new long[]{10, 1000, 6, -1}); // eats 6 of 10 queue ahead
            d.trades[0].add(new long[]{20, 1000, 8, -1}); // eats remaining 4, then 4 fills us
            Replay.Result r = Replay.run(d, new FixedQuote(1000, 1003, 3, 0), 100, 0);
            check(r.finalInvLots == 3, "got inv " + r.finalInvLots);
            Replay.Day d2 = miniDay(3, 1000, 1001, 10, 10);
            d2.trades[0].add(new long[]{10, 1000, 6, -1});
            check(Replay.run(d2, new FixedQuote(1000, 1003, 3, 0), 100, 0).fills == 0, "no fill while queue ahead remains");
        });
        test("replay: no fill when trades stay on the other side of our quote", () -> {
            Replay.Day d = miniDay(3, 1000, 1001, 10, 10);
            d.trades[0].add(new long[]{10, 1001, 50, 1}); // buy at the ask, our ask is higher
            check(Replay.run(d, new FixedQuote(995, 1005, 5, 5), 100, 0).fills == 0, "no fills");
        });
        test("replay: PnL arithmetic (buy 4 at 999, mid later 1010) and fee", () -> {
            Replay.Day d = miniDay(2, 1000, 1001, 100, 100);
            d.bid[1] = 1009; d.ask[1] = 1011;
            d.trades[0].add(new long[]{10, 998, 5, -1});
            Replay.Result r = Replay.run(d, new FixedQuote(999, 1003, 4, 0), 100, 0.001);
            double expectGross = (4 * (1010 - 999)) * Replay.USDT_PER_TICKLOT;
            check(Math.abs(r.grossUsdt - expectGross) < 1e-9, "gross " + r.grossUsdt + " vs " + expectGross);
            double expectFee = 999 * Replay.TICK * 4 * Replay.LOT * 0.001;
            check(Math.abs(r.feesUsdt - expectFee) < 1e-9, "fee " + r.feesUsdt + " vs " + expectFee);
        });
        test("replay: hard cap holds on a random real-shaped tape for every strategy", () -> {
            Random rnd = new Random(3);
            Replay.Day d = miniDay(3000, 100000, 100001, 200, 200);
            long px = 100000;
            for (int i = 0; i < 3000; i++) {
                px += rnd.nextInt(9) - 4;
                d.bid[i] = px; d.ask[i] = px + 1;
                for (int j = 0; j < 4; j++) d.trades[i].add(new long[]{i * 1000L + j, px + rnd.nextInt(5) - 2, 1 + rnd.nextInt(30), rnd.nextBoolean() ? 1 : -1});
            }
            Strategy[] ss = {new FixedSpreadStrategy(1, 20, 100), new AvellanedaStoikovStrategy(Replay.replayParams(false)), new AvellanedaStoikovStrategy(Replay.replayParams(true))};
            for (Strategy s : ss) check(Replay.run(d, s, Replay.CAP_LOTS, 0).maxAbsInvBtc <= Replay.CAP_LOTS * Replay.LOT + 1e-9, "cap");
        });
        test("replay: invariants on real Binance data if it has been downloaded (make replay)", () -> {
            java.nio.file.Path b = java.nio.file.Paths.get("data/BTCUSDT-2024-03-28.book.csv"), t = java.nio.file.Paths.get("data/BTCUSDT-2024-03-28.trades.csv");
            if (!java.nio.file.Files.exists(b) || !java.nio.file.Files.exists(t)) { System.out.println("      (skipped: no data/ directory)"); return; }
            Replay.Day d = Replay.load(b, t);
            check(d.seconds > 1000, "loaded");
            for (boolean prot : new boolean[]{false, true}) {
                Replay.Result r = Replay.run(d, new AvellanedaStoikovStrategy(Replay.replayParams(prot)), Replay.CAP_LOTS, 0.0002);
                check(r.maxAbsInvBtc <= Replay.CAP_LOTS * Replay.LOT + 1e-9, "cap on real data");
            }
        });

        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static Replay.Day miniDay(int seconds, long bid, long ask, int bq, int aq) {
        Replay.Day d = new Replay.Day();
        d.name = "mini"; d.seconds = seconds;
        d.bid = new long[seconds]; d.ask = new long[seconds]; d.bidQty = new int[seconds]; d.askQty = new int[seconds];
        @SuppressWarnings("unchecked") java.util.List<long[]>[] tr = new java.util.List[seconds];
        for (int i = 0; i < seconds; i++) { d.bid[i] = bid; d.ask[i] = ask; d.bidQty[i] = bq; d.askQty[i] = aq; tr[i] = new java.util.ArrayList<>(); }
        d.trades = tr;
        return d;
    }

    /** Posts the same quote every second. */
    static final class FixedQuote implements Strategy {
        final Quote q;
        FixedQuote(long bid, long ask, int bs, int as) { q = new Quote(bid, ask, bs, as); }
        @Override public String name() { return "FixedQuote"; }
        @Override public Quote quote(MarketView v) { return q; }
        @Override public void onFill(Side s, long p, int n, long step) { }
    }

    @SuppressWarnings("unchecked")
    static Supplier<Strategy>[] strategies() { return new Supplier[]{Main.fixed(), Main.asOnly(), Main.full()}; }
}
