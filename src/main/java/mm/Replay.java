package mm;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Replays real Binance BTCUSDT futures data (1-second steps) against a Strategy.
 *
 * Units: price in ticks of 0.1 USDT, quantity in lots of 0.001 BTC. PnL is converted to USDT.
 * Fill model (replay does NOT react to our orders, no market impact): our quote is posted at the start of the
 * second, and cancelled at its end. A real trade print fills us when it trades through our price, or at our price
 * after the displayed queue ahead of us (best-level size at quote time, if we join that level) is used up.
 */
public final class Replay {
    public static final double TICK = 0.1, LOT = 0.001, USDT_PER_TICKLOT = TICK * LOT;

    /** One day of data: per-second book snapshot (end of second) and trades bucketed by second. */
    public static final class Day {
        public String name;
        public int seconds;
        public long[] bid, ask;
        public int[] bidQty, askQty;
        public List<long[]>[] trades; // {ms, priceTicks, qtyLots, aggressorSign (+1 buy aggressor)}
    }

    @SuppressWarnings("unchecked")
    public static Day load(Path book, Path trades) throws IOException {
        Day d = new Day();
        d.name = book.getFileName().toString().replace(".book.csv", "");
        List<String[]> rows = new ArrayList<>();
        try (BufferedReader r = Files.newBufferedReader(book, StandardCharsets.UTF_8)) {
            r.readLine();
            String l;
            while ((l = r.readLine()) != null) rows.add(l.split(","));
        }
        d.seconds = rows.size();
        d.bid = new long[d.seconds]; d.ask = new long[d.seconds];
        d.bidQty = new int[d.seconds]; d.askQty = new int[d.seconds];
        for (int i = 0; i < d.seconds; i++) {
            String[] f = rows.get(i);
            d.bid[i] = Math.round(Double.parseDouble(f[1]) / TICK);
            d.bidQty[i] = (int) Math.round(Double.parseDouble(f[2]) / LOT);
            d.ask[i] = Math.round(Double.parseDouble(f[3]) / TICK);
            d.askQty[i] = (int) Math.round(Double.parseDouble(f[4]) / LOT);
        }
        d.trades = new List[d.seconds];
        for (int i = 0; i < d.seconds; i++) d.trades[i] = new ArrayList<>();
        try (BufferedReader r = Files.newBufferedReader(trades, StandardCharsets.UTF_8)) {
            r.readLine();
            String l;
            while ((l = r.readLine()) != null) {
                String[] f = l.split(",");
                long ms = Long.parseLong(f[0]);
                int sec = (int) (ms / 1000);
                if (sec >= d.seconds) continue;
                long px = Math.round(Double.parseDouble(f[1]) / TICK);
                int q = Math.max(1, (int) Math.round(Double.parseDouble(f[2]) / LOT));
                int sign = f[3].trim().equalsIgnoreCase("true") ? -1 : 1; // buyer is maker => seller aggressed
                d.trades[sec].add(new long[]{ms, px, q, sign});
            }
        }
        return d;
    }

    public static final class Result {
        public String day, strategy;
        public double grossUsdt, feesUsdt, netUsdt, maxDrawdownUsdt, maxAbsInvBtc, volumeBtc, markoutTicksPerLot, pctFillsAdverse;
        public int fills;
        public long cashTickLots;
        public int finalInvLots;
        public boolean haltedByLossLimit;
    }

    /** feeRate is charged on notional of each fill, e.g. 0.0002 = 2 bps. */
    public static Result run(Day d, Strategy strat, int capLots, double feeRate) {
        Result res = new Result();
        res.day = d.name; res.strategy = strat.name();
        double cash = 0, flow = 0, notionalUsdt = 0;
        int inv = 0;
        double peak = 0, maxDd = 0;
        int adverse = 0, fillCount = 0;
        double markoutSum = 0; long markoutVol = 0;
        ArrayDeque<double[]> pend = new ArrayDeque<>(); // {step, sign, price, qty}
        int maxAbs = 0;
        long volLots = 0;
        double lastMid = (d.bid[0] + d.ask[0]) / 2.0;
        for (int i = 0; i < d.seconds; i++) {
            long bb = i == 0 ? d.bid[0] : d.bid[i - 1], ba = i == 0 ? d.ask[0] : d.ask[i - 1];
            int bq = i == 0 ? d.bidQty[0] : d.bidQty[i - 1], aq = i == 0 ? d.askQty[0] : d.askQty[i - 1];
            MarketView mv = new MarketView(i, d.seconds, bb, ba, bq, aq, bq, aq, inv, cash, flow);
            Quote q = strat.quote(mv);
            if (q.bidSize > 0 && q.askSize > 0 && q.bid >= q.ask) throw new IllegalStateException("crossed quote");
            if (q.bidSize > 0 && inv + q.bidSize > capLots) throw new IllegalStateException("bid could breach cap");
            if (q.askSize > 0 && -inv + q.askSize > capLots) throw new IllegalStateException("ask could breach cap");
            int bidRem = q.bidSize, askRem = q.askSize;
            long bidAhead = q.bid == bb ? bq : (q.bid > bb ? 0 : bq);
            long askAhead = q.ask == ba ? aq : (q.ask < ba ? 0 : aq);
            double signed = 0;
            for (long[] t : d.trades[i]) {
                long px = t[1]; int qty = (int) t[2]; int sign = (int) t[3];
                signed += sign * qty;
                if (sign < 0 && bidRem > 0) { // seller aggressed: can hit our bid
                    int fill = 0;
                    if (px < q.bid) fill = bidRem;
                    else if (px == q.bid) {
                        int use = (int) Math.min(qty, bidAhead);
                        bidAhead -= use;
                        fill = Math.min(bidRem, qty - use);
                    }
                    if (fill > 0) {
                        bidRem -= fill; inv += fill; cash -= (double) q.bid * fill;
                        strat.onFill(Side.BUY, q.bid, fill, i);
                        pend.addLast(new double[]{i, 1, q.bid, fill});
                        fillCount++; volLots += fill; notionalUsdt += q.bid * TICK * fill * LOT;
                    }
                } else if (sign > 0 && askRem > 0) {
                    int fill = 0;
                    if (px > q.ask) fill = askRem;
                    else if (px == q.ask) {
                        int use = (int) Math.min(qty, askAhead);
                        askAhead -= use;
                        fill = Math.min(askRem, qty - use);
                    }
                    if (fill > 0) {
                        askRem -= fill; inv -= fill; cash += (double) q.ask * fill;
                        strat.onFill(Side.SELL, q.ask, fill, i);
                        pend.addLast(new double[]{i, -1, q.ask, fill});
                        fillCount++; volLots += fill; notionalUsdt += q.ask * TICK * fill * LOT;
                    }
                }
            }
            flow = 0.7 * flow + 0.3 * signed;
            maxAbs = Math.max(maxAbs, Math.abs(inv));
            double mid = (d.bid[i] + d.ask[i]) / 2.0;
            lastMid = mid;
            while (!pend.isEmpty() && pend.peekFirst()[0] + 5 <= i) {
                double[] m = pend.pollFirst();
                double mo = m[1] * (mid - m[2]);
                markoutSum += mo * m[3]; markoutVol += (long) m[3];
                if (mo < 0) adverse++;
            }
            double pnl = (cash + inv * mid) * USDT_PER_TICKLOT - notionalUsdt * feeRate;
            peak = Math.max(peak, pnl);
            maxDd = Math.max(maxDd, peak - pnl);
        }
        double gross = (cash + inv * lastMid) * USDT_PER_TICKLOT;
        res.grossUsdt = gross;
        res.feesUsdt = notionalUsdt * feeRate;
        res.netUsdt = gross - res.feesUsdt;
        res.maxDrawdownUsdt = maxDd;
        res.maxAbsInvBtc = maxAbs * LOT;
        res.volumeBtc = volLots * LOT;
        res.fills = fillCount;
        res.markoutTicksPerLot = markoutVol == 0 ? 0 : markoutSum / markoutVol;
        res.pctFillsAdverse = fillCount == 0 ? 0 : 100.0 * adverse / fillCount;
        res.finalInvLots = inv;
        if (strat instanceof AvellanedaStoikovStrategy) res.haltedByLossLimit = ((AvellanedaStoikovStrategy) strat).halted();
        return res;
    }

    // ---- strategy factories for replay scale (units: ticks of 0.1 USDT, lots of 0.001 BTC) ----
    public static final int CAP_LOTS = 500;     // 0.5 BTC
    public static final int SIZE_LOTS = 20;     // 0.02 BTC per quote

    public static AvellanedaStoikovStrategy.Params replayParams(boolean protection) {
        AvellanedaStoikovStrategy.Params p = new AvellanedaStoikovStrategy.Params();
        p.inventoryCap = CAP_LOTS;
        p.baseSize = SIZE_LOTS;
        p.lossLimit = 300.0 / USDT_PER_TICKLOT;   // 300 USDT in tick-lots
        p.gamma = 1e-6;
        p.k = 0.02;           // tuned on day 1 only, see tune()
        p.kTox = 0.3;
        p.maxToxHalf = 60;
        p.toxDecay = 0.02;
        p.pauseSteps = 5;
        p.horizon = 50;
        p.minVar = 1.0;
        p.flowScale = 300;                        // lots; typical signed volume per second
        p.useToxicityLayer = protection;
        return p;
    }

    public static void main(String[] args) throws IOException {
        Path dir = Paths.get(args.length > 0 ? args[0] : "data");
        double fee = args.length > 1 ? Double.parseDouble(args[1]) : 0.0002;
        List<Path> books = new ArrayList<>();
        try (java.util.stream.Stream<Path> s = Files.list(dir)) { s.filter(p -> p.toString().endsWith(".book.csv")).sorted().forEach(books::add); }
        if (books.isEmpty()) { System.out.println("No data in " + dir + ". Run: java -cp build mm.Fetch BTCUSDT 2024-03-28 240 data"); return; }
        if (args.length > 2 && args[2].equals("tune")) { tune(books, fee); return; }
        List<Supplier<Strategy>> sups = new ArrayList<>();
        sups.add(() -> new FixedSpreadStrategy(1, SIZE_LOTS, CAP_LOTS));
        sups.add(() -> new FixedSpreadStrategy(5, SIZE_LOTS, CAP_LOTS));
        sups.add(() -> new AvellanedaStoikovStrategy(replayParams(false)));
        sups.add(() -> new AvellanedaStoikovStrategy(replayParams(true)));
        System.out.printf("Replay of real Binance USD-M BTCUSDT data, fee %.1f bps of notional per fill (assumption)%n", fee * 10000);
        System.out.printf("%-12s %-32s %9s %9s %9s %9s %7s %8s %9s %8s%n", "day", "strategy", "grossUSDT", "netUSDT", "maxDD", "maxInvBTC", "fills", "volBTC", "markoutT", "%adverse");
        for (Path b : books) {
            Path t = Paths.get(b.toString().replace(".book.csv", ".trades.csv"));
            Day d = load(b, t);
            for (Supplier<Strategy> sup : sups) {
                Result r = run(d, sup.get(), CAP_LOTS, fee);
                System.out.printf("%-12s %-32s %9.1f %9.1f %9.1f %9.3f %7d %8.2f %9.2f %7.1f%%%n", r.day.replace("BTCUSDT-", ""), r.strategy,
                        r.grossUsdt, r.netUsdt, r.maxDrawdownUsdt, r.maxAbsInvBtc, r.fills, r.volumeBtc, r.markoutTicksPerLot, r.pctFillsAdverse);
            }
        }
    }

    /** Grid search on the FIRST day only (train); the chosen setting is then shown on every day (others are held out). */
    static void tune(List<Path> books, double fee) throws IOException {
        Path b0 = books.get(0);
        Day train = load(b0, Paths.get(b0.toString().replace(".book.csv", ".trades.csv")));
        double bestNet = -1e18; double[] bestP = null;
        System.out.println("TUNING on " + train.name + " only, fee " + fee * 10000 + " bps. Columns: k kTox maxToxHalf toxDecay pause -> gross net maxDD fills");
        for (double k : new double[]{0.02, 0.05, 0.1, 0.3})
            for (double kTox : new double[]{0, 0.1, 0.3})
                for (double cap : new double[]{20, 60})
                    for (double dec : new double[]{0.02, 0.1})
                        for (int pause : new int[]{2, 5}) {
                            AvellanedaStoikovStrategy.Params p = replayParams(true);
                            p.k = k; p.kTox = kTox; p.maxToxHalf = cap; p.toxDecay = dec; p.pauseSteps = pause;
                            Result r = run(train, new AvellanedaStoikovStrategy(p), CAP_LOTS, fee);
                            if (r.netUsdt > bestNet) {
                                bestNet = r.netUsdt; bestP = new double[]{k, kTox, cap, dec, pause};
                                System.out.printf("best so far k=%.2f kTox=%.1f maxToxHalf=%.0f toxDecay=%.2f pause=%d -> gross %.1f net %.1f maxDD %.1f fills %d%n",
                                        k, kTox, cap, dec, pause, r.grossUsdt, r.netUsdt, r.maxDrawdownUsdt, r.fills);
                            }
                        }
        System.out.println("CHOSEN (train best): " + java.util.Arrays.toString(bestP));
        for (Path b : books) {
            Day d = load(b, Paths.get(b.toString().replace(".book.csv", ".trades.csv")));
            AvellanedaStoikovStrategy.Params p = replayParams(true);
            p.k = bestP[0]; p.kTox = bestP[1]; p.maxToxHalf = bestP[2]; p.toxDecay = bestP[3]; p.pauseSteps = (int) bestP[4];
            Result r = run(d, new AvellanedaStoikovStrategy(p), CAP_LOTS, fee);
            System.out.printf("%s %s gross %.1f net %.1f maxDD %.1f fills %d vol %.2f BTC markout %.1f ticks/lot%n", d.name, b == b0 ? "(train)   " : "(held-out)",
                    r.grossUsdt, r.netUsdt, r.maxDrawdownUsdt, r.fills, r.volumeBtc, r.markoutTicksPerLot);
        }
    }

    private Replay() { }
}
