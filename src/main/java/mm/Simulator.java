package mm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Discrete-time market simulation around a limit order book.
 * Hidden fundamental value v follows a random walk plus occasional jumps. Background market makers keep
 * a book around v, noise traders send random market orders, and an informed trader sees each jump a few
 * steps early and trades in its direction (toxic flow). One strategy under test quotes every step.
 */
public final class Simulator {
    private final SimConfig cfg;
    private final boolean checkInvariants;
    private final int inventoryLimitForCheck;

    public Simulator(SimConfig cfg, boolean checkInvariants, int inventoryLimitForCheck) {
        this.cfg = cfg;
        this.checkInvariants = checkInvariants;
        this.inventoryLimitForCheck = inventoryLimitForCheck;
    }

    private static final class Jump {
        final long applyAt; final int delta;
        Jump(long applyAt, int delta) { this.applyAt = applyAt; this.delta = delta; }
    }

    public SimResult run(Strategy strat, long seed) {
        Random rnd = new Random(seed);
        OrderBook book = new OrderBook();
        long nextId = 1;
        double v = cfg.startPrice;
        ArrayDeque<Jump> jumps = new ArrayDeque<>();
        ArrayDeque<long[]> bgLife = new ArrayDeque<>(); // {orderId, expireStep}
        // ids of the strategy's own resting quotes, so requoting is O(1) instead of scanning every resting order
        long[] myIds = new long[2]; int myIdCount = 0;
        double cash = 0;
        int inv = 0;
        double flow = 0;
        int total = cfg.steps;

        SimResult r = new SimResult();
        r.strategy = strat.name();
        r.seed = seed;
        r.steps = total;
        r.pnl = new double[total];
        r.truePnl = new double[total];
        r.inventory = new int[total];
        r.mid = new double[total];
        long absInvSum = 0;
        long lastMid = Math.round(cfg.startPrice);
        double peak = 0, maxDd = 0;
        long totalBought = 0, totalSold = 0;
        ArrayDeque<double[]> markouts = new ArrayDeque<>(); // {liveStep, side sign, price, qty, informed?1:0}
        final int markoutH = 5;
        long cashCheckBuys = 0, cashCheckSells = 0; // notional, for reconciliation

        int totalSteps = cfg.warmup + total;
        for (int t = 0; t < totalSteps; t++) {
            boolean live = t >= cfg.warmup;

            // 1. strategy cancels its old quotes
            for (int k = 0; k < myIdCount; k++) book.cancel(myIds[k]); // no-op if already filled
            myIdCount = 0;

            // 2. fundamental moves
            double z = rnd.nextGaussian();
            v += cfg.diffusionSigma * z;
            double jumpDraw = rnd.nextDouble();
            int jumpSizeDraw = cfg.jumpMin + rnd.nextInt(cfg.jumpMax - cfg.jumpMin + 1);
            boolean jumpUp = rnd.nextBoolean();
            if (jumpDraw < cfg.jumpProb && jumps.isEmpty()) {
                jumps.addLast(new Jump(t + cfg.jumpLead, jumpUp ? jumpSizeDraw : -jumpSizeDraw));
            }

            // 3. background liquidity providers: expire old orders, add new ones around v
            while (!bgLife.isEmpty() && bgLife.peekFirst()[1] <= t) book.cancel(bgLife.pollFirst()[0]);
            long vr = Math.round(v);
            for (Side s : Side.values()) {
                double d = rnd.nextDouble();
                int dist = 1 + (int) (-Math.log(1 - rnd.nextDouble()) * 2);
                int size = 1 + rnd.nextInt(cfg.bgMaxSize);
                if (d >= cfg.bgLimitProb) continue;
                long px = s == Side.BUY ? vr - dist : vr + dist;
                if (s == Side.BUY && book.bestAsk() > 0 && px >= book.bestAsk()) continue;
                if (s == Side.SELL && book.bestBid() > 0 && px <= book.bestBid()) continue;
                Order o = new Order(nextId++, s, px, size, Order.OWNER_BACKGROUND, false, t);
                book.submit(o);
                bgLife.addLast(new long[]{o.id, t + cfg.bgLifetime});
            }

            // 4. the strategy under test quotes
            if (live) {
                MarketView mv = new MarketView(t - cfg.warmup, total, book.bestBid(), book.bestAsk(),
                        book.bidSize(), book.askSize(), book.depth(Side.BUY, 3), book.depth(Side.SELL, 3),
                        inv, cash, flow);
                Quote q = strat.quote(mv);
                validateQuote(q, inv);
                if (q.bidSize > 0 && q.bid > 0) {
                    myIds[myIdCount++] = nextId;
                    book.submit(new Order(nextId++, Side.BUY, q.bid, q.bidSize, Order.OWNER_MM, false, t));
                }
                if (q.askSize > 0 && q.ask > 0) {
                    myIds[myIdCount++] = nextId;
                    book.submit(new Order(nextId++, Side.SELL, q.ask, q.askSize, Order.OWNER_MM, false, t));
                }
            }

            // 5. incoming market orders: draw everything first so the random stream does not depend on the book
            boolean noiseFire = rnd.nextDouble() < cfg.noiseMarketProb;
            Side noiseSide = rnd.nextBoolean() ? Side.BUY : Side.SELL;
            int noiseSize = 1 + rnd.nextInt(cfg.noiseMaxSize);
            boolean informedFire = rnd.nextDouble() < cfg.informedProb;
            boolean informedFirst = rnd.nextBoolean();
            List<Order> flowOrders = new ArrayList<>();
            Order noiseOrder = noiseFire ? marketOrder(nextId++, noiseSide, noiseSize, Order.OWNER_NOISE, t) : null;
            Order informedOrder = null;
            if (!jumps.isEmpty() && informedFire) {
                Jump j = jumps.peekFirst();
                informedOrder = marketOrder(nextId++, j.delta > 0 ? Side.BUY : Side.SELL, cfg.informedSize,
                        Order.OWNER_INFORMED, t);
            }
            if (informedFirst) { add(flowOrders, informedOrder); add(flowOrders, noiseOrder); }
            else { add(flowOrders, noiseOrder); add(flowOrders, informedOrder); }

            double tapeSigned = 0;
            for (Order o : flowOrders) {
                int before = o.qty;
                List<Trade> trades = book.submit(o);
                for (Trade tr : trades) {
                    tapeSigned += tr.aggressor.sign() * tr.qty;
                    boolean weBuy = tr.buyOwner == Order.OWNER_MM;
                    boolean weSell = tr.sellOwner == Order.OWNER_MM;
                    if (!weBuy && !weSell) continue;
                    Side ours = weBuy ? Side.BUY : Side.SELL;
                    if (weBuy) { cash -= (double) tr.price * tr.qty; inv += tr.qty; totalBought += tr.qty; cashCheckBuys += tr.price * tr.qty; }
                    else { cash += (double) tr.price * tr.qty; inv -= tr.qty; totalSold += tr.qty; cashCheckSells += tr.price * tr.qty; }
                    strat.onFill(ours, tr.price, tr.qty, t - cfg.warmup);
                    if (live) {
                        r.fills++;
                        markouts.addLast(new double[]{t - cfg.warmup, ours.sign(), tr.price, tr.qty, o.owner == Order.OWNER_INFORMED ? 1 : 0});
                        r.fillVolume += tr.qty;
                        double edge = (ours == Side.BUY ? v - tr.price : tr.price - v) * tr.qty; // edge vs true value
                        if (o.owner == Order.OWNER_INFORMED) {
                            r.fillsVsInformed++; r.volumeVsInformed += tr.qty; r.adverseCost += edge;
                        } else {
                            r.spreadCaptured += edge;
                        }
                    }
                    if (checkInvariants) {
                        if (tr.qty > before) throw new IllegalStateException("fill larger than order");
                        if (tr.buyOwner == tr.sellOwner) throw new IllegalStateException("self trade");
                    }
                }
            }
            flow = (1 - cfg.flowAlpha) * flow + cfg.flowAlpha * tapeSigned;
            // remove any unfilled IOC remainder (IOC orders never rest, nothing to do)

            // 6. apply a due jump and let background liquidity reprice
            if (!jumps.isEmpty() && jumps.peekFirst().applyAt <= t) {
                v += jumps.pollFirst().delta;
                long nv = Math.round(v);
                for (Order o : book.resting(Side.BUY)) {
                    if (o.owner == Order.OWNER_BACKGROUND && o.price > nv - 1) book.cancel(o.id);
                }
                for (Order o : book.resting(Side.SELL)) {
                    if (o.owner == Order.OWNER_BACKGROUND && o.price < nv + 1) book.cancel(o.id);
                }
            }

            // 7. invariants and bookkeeping
            if (checkInvariants) {
                if (book.isCrossed()) throw new IllegalStateException("book crossed at step " + t);
                if (inv != totalBought - totalSold) throw new IllegalStateException("inventory mismatch");
                if (Math.abs(inv) > inventoryLimitForCheck) throw new IllegalStateException("inventory cap breached: " + inv);
                if (Math.abs(cash - (cashCheckSells - cashCheckBuys)) > 1e-6) throw new IllegalStateException("cash mismatch");
            }
            if (book.bestBid() > 0 && book.bestAsk() > 0) lastMid = Math.round((book.bestBid() + book.bestAsk()) / 2.0);
            if (live) {
                int i = t - cfg.warmup;
                double mid = book.bestBid() > 0 && book.bestAsk() > 0 ? (book.bestBid() + book.bestAsk()) / 2.0 : lastMid;
                r.mid[i] = mid;
                r.pnl[i] = cash + inv * mid;
                r.truePnl[i] = cash + inv * v;
                r.inventory[i] = inv;
                while (!markouts.isEmpty() && markouts.peekFirst()[0] + markoutH <= i) {
                    double[] m = markouts.pollFirst();
                    double mo = m[1] * (mid - m[2]) * m[3]; // positive = price moved in our favour
                    if (m[4] == 1) { r.informedMarkoutSum += mo; r.informedMarkoutVol += (long) m[3]; }
                    else { r.noiseMarkoutSum += mo; r.noiseMarkoutVol += (long) m[3]; }
                }
                absInvSum += Math.abs(inv);
                r.maxAbsInventory = Math.max(r.maxAbsInventory, Math.abs(inv));
                peak = Math.max(peak, r.pnl[i]);
                maxDd = Math.max(maxDd, peak - r.pnl[i]);
            }
        }
        r.finalPnl = r.pnl[total - 1];
        r.finalTruePnl = r.truePnl[total - 1];
        r.maxDrawdown = maxDd;
        r.meanAbsInventory = absInvSum / (double) total;
        double sum = 0, sq = 0;
        for (int i = 1; i < total; i++) { double d = r.pnl[i] - r.pnl[i - 1]; sum += d; sq += d * d; }
        double mean = sum / (total - 1);
        double sd = Math.sqrt(Math.max(1e-12, sq / (total - 1) - mean * mean));
        r.sharpe = mean / sd;
        if (strat instanceof AvellanedaStoikovStrategy) r.halted = ((AvellanedaStoikovStrategy) strat).halted();
        return r;
    }

    private static void add(List<Order> l, Order o) { if (o != null) l.add(o); }

    private static Order marketOrder(long id, Side s, int size, int owner, long t) {
        return new Order(id, s, s == Side.BUY ? Long.MAX_VALUE : 0L, size, owner, true, t);
    }

    private void validateQuote(Quote q, int inv) {
        if (!checkInvariants) return;
        if (q.bidSize > 0 && q.askSize > 0 && q.bid >= q.ask) throw new IllegalStateException("quote crossed: " + q.bid + " >= " + q.ask);
        if (q.bidSize < 0 || q.askSize < 0) throw new IllegalStateException("negative size");
        if (inv + q.bidSize > inventoryLimitForCheck && q.bidSize > 0)
            throw new IllegalStateException("bid could breach inventory cap");
        if (-inv + q.askSize > inventoryLimitForCheck && q.askSize > 0)
            throw new IllegalStateException("ask could breach inventory cap");
    }
}
