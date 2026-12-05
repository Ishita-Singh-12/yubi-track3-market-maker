package mm;

/** Naive benchmark: quote mid +/- fixed half spread, constant size, hard inventory cap only. */
public final class FixedSpreadStrategy implements Strategy {
    private final int halfSpread;
    private final int size;
    private final int cap;
    private double lastMid = Double.NaN; // no assumed price level

    public FixedSpreadStrategy(int halfSpread, int size, int cap) {
        this.halfSpread = halfSpread;
        this.size = size;
        this.cap = cap;
    }

    @Override public String name() { return "FixedSpread(" + halfSpread + ")"; }

    @Override
    public Quote quote(MarketView v) {
        if (v.bestBid > 0 && v.bestAsk > 0) lastMid = (v.bestBid + v.bestAsk) / 2.0;
        if (Double.isNaN(lastMid)) return Quote.none();
        long bid = (long) Math.floor(lastMid - halfSpread);
        long ask = (long) Math.ceil(lastMid + halfSpread);
        if (ask <= bid) ask = bid + 1;
        int bs = Math.max(0, Math.min(size, cap - v.inventory));
        int as = Math.max(0, Math.min(size, cap + v.inventory));
        return new Quote(bid, ask, bs, as);
    }

    @Override public void onFill(Side ourSide, long price, int qty, long step) { }
}
