package mm;

public interface Strategy {
    String name();

    /** Called once per step before the flow arrives. Return the quotes to post. */
    Quote quote(MarketView v);

    /** Called for each of our fills. */
    void onFill(Side ourSide, long price, int qty, long step);
}
