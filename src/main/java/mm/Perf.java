package mm;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Random;

/**
 * Latency and throughput measurements. Prints its own environment so the numbers are reproducible.
 *   1. Strategy.quote() latency percentiles inside a real simulation (JIT warmed up).
 *   2. End-to-end simulation throughput (steps per second, all components).
 *   3. OrderBook operation throughput.
 *   4. Cost of the per-step cancel scan as the number of resting orders grows (scalability probe).
 */
public final class Perf {

    /** Wraps a strategy and records the wall time of every quote() call. */
    static final class Timed implements Strategy {
        final Strategy in; final long[] ns; int n;
        Timed(Strategy in, int cap) { this.in = in; this.ns = new long[cap]; }
        public String name() { return in.name(); }
        public Quote quote(MarketView v) {
            long t0 = System.nanoTime();
            Quote q = in.quote(v);
            long d = System.nanoTime() - t0;
            if (n < ns.length) ns[n++] = d;
            return q;
        }
        public void onFill(Side s, long p, int q, long step) { in.onFill(s, p, q, step); }
    }

    static String cpuModel() {
        try {
            for (String l : Files.readAllLines(Paths.get("/proc/cpuinfo")))
                if (l.startsWith("model name")) return l.substring(l.indexOf(':') + 1).trim();
        } catch (IOException | RuntimeException e) { /* not Linux */ }
        return "unknown";
    }

    static long pct(long[] sorted, int n, double p) { return sorted[Math.min(n - 1, (int) Math.ceil(p * n) - 1)]; }

    public static void main(String[] args) throws IOException {
        StringBuilder out = new StringBuilder();
        out.append(String.format("env: java %s (%s), %s %s, cpu '%s', %d logical cores, max heap %d MB%n",
                System.getProperty("java.version"), System.getProperty("java.vm.name"), System.getProperty("os.name"),
                System.getProperty("os.arch"), cpuModel(), Runtime.getRuntime().availableProcessors(),
                Runtime.getRuntime().maxMemory() >> 20));
        out.append("note: in Docker on macOS/Windows the container runs in a VM; numbers are for that VM.\n");

        SimConfig cfg = new SimConfig();
        cfg.steps = 20000;
        Simulator sim = new Simulator(cfg, false, Main.CAP);

        // warm-up so the JIT has compiled the hot paths
        for (int i = 0; i < 4; i++) sim.run(Main.full().get(), 900 + i);

        // 1 + 2: latency of quote(), and end-to-end steps/s, over 10 unseen seeds
        int runs = 10;
        long wall = 0;
        long[] all = new long[runs * cfg.steps];
        int total = 0;
        for (int i = 0; i < runs; i++) {
            Timed ti = new Timed(Main.full().get(), cfg.steps);
            long t0 = System.nanoTime();
            sim.run(ti, 5000 + i);
            wall += System.nanoTime() - t0;
            System.arraycopy(ti.ns, 0, all, total, ti.n); total += ti.n;
        }
        long[] s = Arrays.copyOf(all, total); Arrays.sort(s);
        out.append(String.format("quote() latency over %d calls (ns): p50 %d, p90 %d, p99 %d, p99.9 %d, max %d, mean %.0f%n",
                total, pct(s, total, .50), pct(s, total, .90), pct(s, total, .99), pct(s, total, .999), s[total - 1],
                Arrays.stream(s).average().orElse(0)));
        out.append(String.format("end-to-end simulation (book + flow + agent, invariant checks off): %.0f steps/s (%d steps in %.2f s)%n",
                total / (wall / 1e9), total, wall / 1e9));

        // 3: order book microbenchmark, resting book of ~60 orders, random limit/cancel/market mix
        {
            OrderBook b = new OrderBook(); Random r = new Random(1); long id = 1; long ops = 0;
            long[] live = new long[200_000]; int ln = 0;
            long t0 = System.nanoTime();
            for (int i = 0; i < 3_000_000; i++) {
                double x = r.nextDouble();
                if (x < 0.45) {
                    Side sd = r.nextBoolean() ? Side.BUY : Side.SELL;
                    long px = 10000 + (sd == Side.BUY ? -1 - r.nextInt(8) : 1 + r.nextInt(8));
                    b.submit(new Order(id, sd, px, 1 + r.nextInt(5), 0, false, 0));
                    if (ln < live.length) live[ln++] = id; id++;
                } else if (x < 0.90) {
                    if (ln > 0) { int k = r.nextInt(ln); b.cancel(live[k]); live[k] = live[--ln]; }
                } else {
                    Side sd = r.nextBoolean() ? Side.BUY : Side.SELL;
                    b.submit(new Order(id++, sd, sd == Side.BUY ? Long.MAX_VALUE : 0L, 1 + r.nextInt(4), 1, true, 0));
                }
                ops++;
            }
            double sec = (System.nanoTime() - t0) / 1e9;
            out.append(String.format("order book: %.2f M ops/s (limit 45%%, cancel 45%%, market 10%%; %d ops, resting %d at end)%n", ops / sec / 1e6, ops, b.orderCount()));
        }

        // 4: scalability probe. Requoting needs the strategy's own resting orders. OrderBook.restingIds() finds them by
        // scanning every resting order (O(N)); the Simulator now remembers its own ids instead (O(1)). Compare both
        // against the cost of the TreeMap work (2 submits + 2 cancels), as the number of resting orders grows.
        out.append("scalability probe (ns per requote step; scan = old full scan, book ops = 2 submits + 2 cancels on the TreeMap book):\n");
        for (int n : new int[]{60, 600, 6000, 60000}) {
            OrderBook b = new OrderBook(); long id = 1;
            for (int i = 0; i < n; i++) { Side sd = (i & 1) == 0 ? Side.BUY : Side.SELL; b.submit(new Order(id++, sd, sd == Side.BUY ? 9000 - (i % 500) : 11000 + (i % 500), 1, Order.OWNER_BACKGROUND, false, 0)); }
            int iters = Math.max(2000, 4_000_000 / n);
            double scan = 0, ops = 0;
            for (int w = 0; w < 3; w++) {
                long ts = 0, tc = 0;
                for (int i = 0; i < iters; i++) {
                    long t0 = System.nanoTime();
                    b.submit(new Order(id, Side.BUY, 9500, 1, Order.OWNER_MM, false, 0)); id++;
                    b.submit(new Order(id, Side.SELL, 10500, 1, Order.OWNER_MM, false, 0)); id++;
                    long t1 = System.nanoTime(); tc += t1 - t0;
                    java.util.List<Long> ids = b.restingIds(Order.OWNER_MM);
                    long t2 = System.nanoTime(); ts += t2 - t1;
                    for (long x : ids) b.cancel(x);
                    tc += System.nanoTime() - t2;
                }
                scan = ts / (double) iters; ops = tc / (double) iters;
            }
            out.append(String.format("  resting %6d: scan %8.0f ns | book ops %6.0f ns%n", n, scan, ops));
        }
        System.out.print(out);
        if (args.length > 0) { Files.createDirectories(Paths.get(args[0])); Files.write(Paths.get(args[0], "perf.txt"), out.toString().getBytes()); }
    }
    private Perf() { }
}
