package mm;

import java.util.ArrayDeque;

/**
 * Avellaneda-Stoikov market maker with a microprice fair value, a flow-toxicity layer and risk limits.
 *
 * fair      = microprice + beta * signedFlow
 * reserve   = fair - q * gamma * sigma^2 * tau
 * halfSpread= 0.5*(gamma*sigma^2*tau + (2/gamma)*ln(1+gamma/k)) + kTox*toxicity + kFlow*|flow|
 * toxicity  = EWMA of adverse markout of our own fills, measured H steps after each fill
 */
public final class AvellanedaStoikovStrategy implements Strategy {

    public static final class Params {
        public double gamma = 0.0033;      // risk aversion
        public double k = 1.0;            // order arrival decay (per tick)
        public int baseSize = 7;
        public int inventoryCap = 60;     // hard cap, per side
        public double lossLimit = 4000;   // ticks; stop adding risk below -lossLimit
        public double beta = 2.1;         // fair-price shift per unit of signed flow
        public double kTox = 2.05;        // spread added per tick of average adverse markout
        public double kFlow = 1.49;       // spread added per unit of |signed flow|
        public int markoutHorizon = 5;
        public double toxAlpha = 0.143;
        public double volAlpha = 0.05;
        public double minVar = 0.25;
        public double horizon = 50;       // steps that scale the time-risk terms
        public int pauseSteps = 3;        // pause after a fast move
        public double jumpSigmas = 5.73;   // a move this many sigmas in one step triggers the pause
        public double toxDecay = 0.0;      // per-step decay of the toxicity score, so a quiet bot can recover
        public double maxToxHalf = 1e9;    // cap on the spread added by toxicity, in ticks
        public double flowScale = 1.0;    // divides the public signed flow so beta/kFlow are unit-free
        public boolean useToxicityLayer = true;
    }

    private static final class Pending {
        final long step; final Side side; final long price;
        Pending(long step, Side side, long price) { this.step = step; this.side = side; this.price = price; }
    }

    private final Params p;
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    // No price level is assumed: both stay NaN until the first two-sided book is seen.
    private double lastMid = Double.NaN;
    private double prevMid = Double.NaN;
    private double var = 0.5;
    private double tox = 0;
    private long pausedUntil = -1;
    private boolean halted = false;

    public AvellanedaStoikovStrategy(Params p) { this.p = p; }

    @Override public String name() { return p.useToxicityLayer ? "AvellanedaStoikov+Protection" : "AvellanedaStoikov"; }

    public double toxicity() { return tox; }

    public boolean halted() { return halted; }

    @Override
    public Quote quote(MarketView v) {
        if (v.bestBid > 0 && v.bestAsk > 0) {
            lastMid = (v.bestBid + v.bestAsk) / 2.0;
        }
        if (Double.isNaN(lastMid)) return Quote.none(); // never saw a two-sided book: do not quote blind
        if (Double.isNaN(prevMid)) prevMid = lastMid;   // first observation is not a "move"
        double move = lastMid - prevMid;
        prevMid = lastMid;
        double sigma = Math.sqrt(Math.max(var, p.minVar));
        boolean fast = Math.abs(move) > p.jumpSigmas * sigma;
        var = (1 - p.volAlpha) * var + p.volAlpha * move * move;
        if (p.useToxicityLayer && fast) pausedUntil = v.step + p.pauseSteps;

        tox *= 1 - p.toxDecay;
        // markout of past fills
        while (!pending.isEmpty() && pending.peekFirst().step + p.markoutHorizon <= v.step) {
            Pending f = pending.pollFirst();
            double markout = f.side == Side.BUY ? lastMid - f.price : f.price - lastMid;
            tox = (1 - p.toxAlpha) * tox + p.toxAlpha * (-markout);
        }

        // microprice: leans toward the side with more size waiting
        double flow = v.signedFlow / p.flowScale;
        double fair = lastMid;
        if (v.bestBid > 0 && v.bestAsk > 0 && v.bidSize + v.askSize > 0) {
            fair = (v.bestBid * (double) v.askSize + v.bestAsk * (double) v.bidSize) / (v.bidSize + v.askSize);
        }
        if (p.useToxicityLayer) fair += p.beta * flow;

        double tau = Math.max(0.05, 1.0 - (double) v.step / v.totalSteps);
        double s2 = Math.max(var, p.minVar);
        double reserve = fair - v.inventory * p.gamma * s2 * tau * p.horizon;
        double half = 0.5 * (p.gamma * s2 * tau * p.horizon + (2.0 / p.gamma) * Math.log(1 + p.gamma / p.k));
        int size = p.baseSize;
        if (p.useToxicityLayer) {
            half += Math.min(p.maxToxHalf, p.kTox * Math.max(0, tox)) + p.kFlow * Math.abs(flow);
            if (tox > 1.0) size = Math.max(1, (int) Math.round(p.baseSize / (1 + tox)));
        }
        half = Math.max(half, 1.0);

        long bid = (long) Math.floor(reserve - half);
        long ask = (long) Math.ceil(reserve + half);
        if (ask <= bid) ask = bid + 1;
        // post-only: never cross the visible book
        if (v.bestAsk > 0 && bid >= v.bestAsk) bid = v.bestAsk - 1;
        if (v.bestBid > 0 && ask <= v.bestBid) ask = v.bestBid + 1;
        if (ask <= bid) ask = bid + 1;

        int bs = size, as = size;
        // hard inventory caps: never quote a side that could push past the cap
        if (v.inventory + bs > p.inventoryCap) bs = Math.max(0, p.inventoryCap - v.inventory);
        if (-v.inventory + as > p.inventoryCap) as = Math.max(0, p.inventoryCap + v.inventory);

        // loss limit: only quote the side that reduces inventory
        double pnl = v.cash + v.inventory * lastMid;
        if (pnl < -p.lossLimit) {
            halted = true;
            if (v.inventory > 0) bs = 0; else if (v.inventory < 0) as = 0; else { bs = 0; as = 0; }
        }
        if (p.useToxicityLayer && v.step <= pausedUntil) {
            // fast move: stop quoting the side that would be run over
            if (move > 0) as = 0; else bs = 0;
            if (Math.abs(move) > 0 && v.step < pausedUntil) { bs = 0; as = 0; }
        }
        return new Quote(bid, ask, bs, as);
    }

    @Override
    public void onFill(Side ourSide, long price, int qty, long step) {
        pending.addLast(new Pending(step, ourSide, price));
    }
}
