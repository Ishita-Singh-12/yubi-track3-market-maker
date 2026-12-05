package mm;

/** Two-sided quote in ticks. A size of 0 means no quote on that side. */
public final class Quote {
    public final long bid;
    public final long ask;
    public final int bidSize;
    public final int askSize;

    public Quote(long bid, long ask, int bidSize, int askSize) {
        this.bid = bid;
        this.ask = ask;
        this.bidSize = bidSize;
        this.askSize = askSize;
    }

    public static Quote none() {
        return new Quote(0, 0, 0, 0);
    }
}
