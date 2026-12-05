package mm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Limit order book with price-time priority and a matching engine. */
public final class OrderBook {
    private final TreeMap<Long, ArrayDeque<Order>> bids = new TreeMap<>(Collections.reverseOrder());
    private final TreeMap<Long, ArrayDeque<Order>> asks = new TreeMap<>();
    private final Map<Long, Order> byId = new HashMap<>();

    /** Matches the order against the book, rests any remainder unless IOC. */
    public List<Trade> submit(Order o) {
        List<Trade> out = new ArrayList<>();
        TreeMap<Long, ArrayDeque<Order>> opp = o.side == Side.BUY ? asks : bids;
        while (o.qty > 0 && !opp.isEmpty()) {
            Map.Entry<Long, ArrayDeque<Order>> e = opp.firstEntry();
            long p = e.getKey();
            if (o.side == Side.BUY ? p > o.price : p < o.price) break;
            ArrayDeque<Order> q = e.getValue();
            Order m = q.peekFirst();
            int f = Math.min(o.qty, m.qty);
            m.qty -= f;
            o.qty -= f;
            int buyOwner = o.side == Side.BUY ? o.owner : m.owner;
            int sellOwner = o.side == Side.BUY ? m.owner : o.owner;
            out.add(new Trade(p, f, buyOwner, sellOwner, o.side, o.step, m.id, o.id));
            if (m.qty == 0) {
                q.pollFirst();
                byId.remove(m.id);
                if (q.isEmpty()) opp.remove(p);
            }
        }
        if (o.qty > 0 && !o.ioc) {
            TreeMap<Long, ArrayDeque<Order>> own = o.side == Side.BUY ? bids : asks;
            own.computeIfAbsent(o.price, k -> new ArrayDeque<>()).addLast(o);
            byId.put(o.id, o);
        }
        return out;
    }

    public boolean cancel(long id) {
        Order o = byId.remove(id);
        if (o == null) return false;
        TreeMap<Long, ArrayDeque<Order>> side = o.side == Side.BUY ? bids : asks;
        ArrayDeque<Order> q = side.get(o.price);
        q.remove(o);
        if (q.isEmpty()) side.remove(o.price);
        return true;
    }

    public boolean contains(long id) {
        return byId.containsKey(id);
    }

    public long bestBid() {
        return bids.isEmpty() ? -1 : bids.firstKey();
    }

    public long bestAsk() {
        return asks.isEmpty() ? -1 : asks.firstKey();
    }

    public int bidSize() {
        return bids.isEmpty() ? 0 : levelSize(bids.firstEntry().getValue());
    }

    public int askSize() {
        return asks.isEmpty() ? 0 : levelSize(asks.firstEntry().getValue());
    }

    /** Total resting size on a side, summed over the top n price levels. */
    public int depth(Side side, int n) {
        TreeMap<Long, ArrayDeque<Order>> m = side == Side.BUY ? bids : asks;
        int total = 0, i = 0;
        for (ArrayDeque<Order> q : m.values()) {
            if (i++ >= n) break;
            total += levelSize(q);
        }
        return total;
    }

    public boolean isCrossed() {
        return !bids.isEmpty() && !asks.isEmpty() && bids.firstKey() >= asks.firstKey();
    }

    public int orderCount() {
        return byId.size();
    }

    /** Orders of one owner that are currently resting, e.g. to cancel and requote. */
    public List<Long> restingIds(int owner) {
        List<Long> ids = new ArrayList<>();
        for (Order o : byId.values()) if (o.owner == owner) ids.add(o.id);
        return ids;
    }

    public List<Order> resting(Side side) {
        List<Order> l = new ArrayList<>();
        for (ArrayDeque<Order> q : (side == Side.BUY ? bids : asks).values()) l.addAll(q);
        return l;
    }

    private static int levelSize(ArrayDeque<Order> q) {
        int s = 0;
        for (Order o : q) s += o.qty;
        return s;
    }
}
