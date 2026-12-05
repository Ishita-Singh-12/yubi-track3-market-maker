package mm;

/** A limit or IOC (market-like) order. Prices are integer ticks. */
public final class Order {
    public static final int OWNER_BACKGROUND = 0;
    public static final int OWNER_MM = 1;
    public static final int OWNER_INFORMED = 2;
    public static final int OWNER_NOISE = 3;

    public final long id;
    public final Side side;
    public final long price;
    public int qty;
    public final int owner;
    public final boolean ioc;
    public final long step;

    public Order(long id, Side side, long price, int qty, int owner, boolean ioc, long step) {
        if (qty <= 0) throw new IllegalArgumentException("qty must be positive");
        this.id = id;
        this.side = side;
        this.price = price;
        this.qty = qty;
        this.owner = owner;
        this.ioc = ioc;
        this.step = step;
    }
}
