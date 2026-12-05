package mm;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Runs the benchmark: naive fixed-spread vs Avellaneda-Stoikov vs A-S with the protection layer. */
public final class Main {
    static final int CAP = 60;

    static Supplier<Strategy> fixed() { return () -> new FixedSpreadStrategy(1, 5, CAP); }

    static Supplier<Strategy> asOnly() {
        return () -> {
            AvellanedaStoikovStrategy.Params p = new AvellanedaStoikovStrategy.Params();
            p.inventoryCap = CAP; p.useToxicityLayer = false;
            return new AvellanedaStoikovStrategy(p);
        };
    }

    static Supplier<Strategy> full() {
        return () -> {
            AvellanedaStoikovStrategy.Params p = new AvellanedaStoikovStrategy.Params();
            p.inventoryCap = CAP;
            return new AvellanedaStoikovStrategy(p);
        };
    }

    public static void main(String[] args) throws IOException {
        int seeds = args.length > 0 ? Integer.parseInt(args[0]) : 30;
        Path out = Paths.get(args.length > 1 ? args[1] : "results");
        Files.createDirectories(out);
        SimConfig base = new SimConfig();
        StringBuilder md = new StringBuilder();
        String[] regimes = {"baseline", "stress"};
        long[] seedBase = {1, 1000};
        SimConfig[] cfgs = {base, base.stressed()};
        List<String> csv = new ArrayList<>();
        csv.add("regime,strategy,seeds,mean_pnl,std_pnl,worst_pnl,mean_sharpe,mean_max_drawdown,mean_max_abs_inv,mean_fills,pct_fills_vs_informed,mean_markout_noise,mean_markout_informed");
        for (int ri = 0; ri < 2; ri++) {
            @SuppressWarnings("unchecked")
            Supplier<Strategy>[] sups = new Supplier[]{fixed(), asOnly(), full()};
            Simulator sim = new Simulator(cfgs[ri], true, CAP);
            System.out.println("== regime: " + regimes[ri] + " (" + seeds + " seeds, " + cfgs[ri].steps + " steps each, out-of-sample seeds start at " + seedBase[ri] + ")");
            System.out.printf("%-32s %10s %9s %10s %8s %9s %8s %7s %9s%n", "strategy", "meanPnl", "stdPnl", "worstPnl", "sharpe", "maxDD", "maxInv", "fills", "%informed");
            for (Supplier<Strategy> sup : sups) {
                double[] pnl = new double[seeds];
                double sh = 0, dd = 0, inv = 0, fills = 0, infFrac = 0, edgeN = 0, edgeI = 0;
                String name = null;
                for (int s = 0; s < seeds; s++) {
                    Strategy st = sup.get();
                    SimResult r = sim.run(st, seedBase[ri] + s);
                    name = r.strategy;
                    pnl[s] = r.finalPnl; sh += r.sharpe; dd += r.maxDrawdown; inv += r.maxAbsInventory;
                    fills += r.fills; infFrac += r.fills == 0 ? 0 : r.fillsVsInformed / (double) r.fills;
                    edgeN += r.noiseMarkoutPerUnit(); edgeI += r.informedMarkoutPerUnit();
                    if (s == 0 && ri == 0) writeSeries(out, r);
                }
                double mean = mean(pnl), sd = std(pnl), worst = min(pnl);
                System.out.printf("%-32s %10.0f %9.0f %10.0f %8.3f %9.0f %8.1f %7.0f %8.1f%%%n", name, mean, sd, worst,
                        sh / seeds, dd / seeds, inv / seeds, fills / seeds, 100 * infFrac / seeds);
                csv.add(String.format("%s,%s,%d,%.1f,%.1f,%.1f,%.4f,%.1f,%.1f,%.1f,%.2f,%.3f,%.3f", regimes[ri], name, seeds, mean, sd,
                        worst, sh / seeds, dd / seeds, inv / seeds, fills / seeds, 100 * infFrac / seeds, edgeN / seeds, edgeI / seeds));
            }
        }
        Files.write(out.resolve("summary.csv"), csv);
        // charts for seed 1 baseline
        double[][] pnls = new double[3][];
        double[][] invs = new double[3][];
        String[] names = new String[3];
        Simulator sim = new Simulator(base, true, CAP);
        @SuppressWarnings("unchecked")
        Supplier<Strategy>[] sups = new Supplier[]{fixed(), asOnly(), full()};
        for (int i = 0; i < 3; i++) {
            SimResult r = sim.run(sups[i].get(), 1);
            pnls[i] = r.pnl; invs[i] = toD(r.inventory); names[i] = r.strategy;
        }
        Chart.lines(out.resolve("pnl.png").toString(), "PnL over time, seed 1 (ticks, marked to mid)", names, pnls);
        Chart.lines(out.resolve("inventory.png").toString(), "Inventory over time, seed 1", names, invs);
        System.out.println("Wrote " + out.toAbsolutePath() + "/{summary.csv,pnl.png,inventory.png,seed1_*.csv}");
    }

    private static void writeSeries(Path out, SimResult r) throws IOException {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("seed1_" + safeName(r.strategy) + ".csv")))) {
            w.println("step,mid,pnl,true_pnl,inventory");
            for (int i = 0; i < r.steps; i++) w.println(i + "," + r.mid[i] + "," + r.pnl[i] + "," + r.truePnl[i] + "," + r.inventory[i]);
        }
    }

    /** File-system-safe form of a strategy name: no parentheses, plus signs or spaces (they break shells and URLs). */
    static String safeName(String n) { return n.replaceAll("[^A-Za-z0-9.-]+", "_").replaceAll("^_+|_+$", ""); }

    private static double[] toD(int[] a) { double[] d = new double[a.length]; for (int i = 0; i < a.length; i++) d[i] = a[i]; return d; }
    private static double mean(double[] a) { double s = 0; for (double x : a) s += x; return s / a.length; }
    private static double min(double[] a) { double m = Double.MAX_VALUE; for (double x : a) m = Math.min(m, x); return m; }
    private static double std(double[] a) { double m = mean(a), s = 0; for (double x : a) s += (x - m) * (x - m); return Math.sqrt(s / a.length); }

    private Main() { }
}
