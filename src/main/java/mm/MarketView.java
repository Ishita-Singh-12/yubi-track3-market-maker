package mm;

/** Everything a strategy may see. The hidden fundamental value is not part of it. */
public final class MarketView {
    public final long step;
    public final long totalSteps;
    public final long bestBid;   // -1 if empty
    public final long bestAsk;   // -1 if empty
    public final int bidSize;
    public final int askSize;
    public final int bidDepth;   // top 3 levels
    public final int askDepth;
    public final int inventory;
    public final double cash;
    public final double signedFlow; // EWMA of signed market-order volume, public tape

    public MarketView(long step, long totalSteps, long bestBid, long bestAsk, int bidSize, int askSize,
                      int bidDepth, int askDepth, int inventory, double cash, double signedFlow) {
        this.step = step;
        this.totalSteps = totalSteps;
        this.bestBid = bestBid;
        this.bestAsk = bestAsk;
        this.bidSize = bidSize;
        this.askSize = askSize;
        this.bidDepth = bidDepth;
        this.askDepth = askDepth;
        this.inventory = inventory;
        this.cash = cash;
        this.signedFlow = signedFlow;
    }
}
