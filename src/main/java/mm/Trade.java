package mm;

public final class Trade {
    public final long price;
    public final int qty;
    public final int buyOwner;
    public final int sellOwner;
    public final Side aggressor;
    public final long step;
    public final long makerOrderId;
    public final long takerOrderId;

    public Trade(long price, int qty, int buyOwner, int sellOwner, Side aggressor, long step,
                 long makerOrderId, long takerOrderId) {
        this.price = price;
        this.qty = qty;
        this.buyOwner = buyOwner;
        this.sellOwner = sellOwner;
        this.aggressor = aggressor;
        this.step = step;
        this.makerOrderId = makerOrderId;
        this.takerOrderId = takerOrderId;
    }
}
