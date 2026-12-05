package mm;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.function.Supplier;

/**
 * Out-of-sample robustness sweep. The agent was tuned on one simulator setting; this runs the three bots on
 * markets it never saw (different price level, informed-flow strength and lead time, volatility, jump size,
 * book depth). The simulator's invariant checker is on for every run, so any breach aborts the sweep.
 * Reports the cases the agent loses to the naive bot as well as the ones it wins.
 */
public final class Sweep {
    static final int SEEDS = 16, STEPS = 10000;
    static final long SEED0 = 7000;

    static double[] run(SimConfig c, Supplier<Strategy> s) {
        c.steps = STEPS;
        Simulator sim = new Simulator(c, true, Main.CAP);
        double[] pnl = new double[SEEDS];
        for (int i = 0; i < SEEDS; i++) pnl[i] = sim.run(s.get(), SEED0 + i).finalPnl;
        double m = 0; for (double x : pnl) m += x; m /= SEEDS;
        double v = 0, worst = Double.MAX_VALUE;
        for (double x : pnl) { v += (x - m) * (x - m); worst = Math.min(worst, x); }
        return new double[]{m, Math.sqrt(v / (SEEDS - 1) / SEEDS), worst};
    }

    interface Tweak { void apply(SimConfig c); }

    public static void main(String[] args) throws IOException {
        Object[][] regimes = {
            {"default (tuning regime)", (Tweak) c -> { }},
            {"price level 5000", (Tweak) c -> c.startPrice = 5000},
            {"price level 25000", (Tweak) c -> c.startPrice = 25000},
            {"price level 700000", (Tweak) c -> c.startPrice = 700000},
            {"no informed flow (benign)", (Tweak) c -> c.informedProb = 0.0},
            {"informedProb 0.4 (stealthy)", (Tweak) c -> c.informedProb = 0.4},
            {"informed lead 1 step", (Tweak) c -> c.jumpLead = 1},
            {"informed lead 8 steps", (Tweak) c -> c.jumpLead = 8},
            {"4x more information events", (Tweak) c -> c.jumpProb = 0.04},
            {"jumps 30-60 ticks", (Tweak) c -> { c.jumpMin = 30; c.jumpMax = 60; }},
            {"jumps 300-500 ticks, rare", (Tweak) c -> { c.jumpMin = 300; c.jumpMax = 500; c.jumpProb = 0.002; }},
            {"3x diffusion volatility", (Tweak) c -> c.diffusionSigma = 0.9},
            {"quiet noise flow (0.2)", (Tweak) c -> c.noiseMarketProb = 0.2},
            {"thin background book (0.2)", (Tweak) c -> c.bgLimitProb = 0.2},
            {"deep background book (0.9)", (Tweak) c -> c.bgLimitProb = 0.9},
        };
        StringBuilder out = new StringBuilder();
        out.append(String.format("Robustness sweep: %d seeds x %d steps per cell (seeds %d+), PnL in ticks, invariant checks ON%n", SEEDS, STEPS, SEED0));
        out.append(String.format("%-30s %10s %10s %10s %8s %10s  %s%n", "regime", "fixed", "plain A-S", "agent", "+-se", "agent worst", "agent vs fixed"));
        int wins = 0;
        for (Object[] r : regimes) {
            Tweak tw = (Tweak) r[1];
            SimConfig c1 = new SimConfig(), c2 = new SimConfig(), c3 = new SimConfig();
            tw.apply(c1); tw.apply(c2); tw.apply(c3);
            double[] f = run(c1, Main.fixed()), a = run(c2, Main.asOnly()), p = run(c3, Main.full());
            boolean win = p[0] > f[0]; if (win) wins++;
            out.append(String.format("%-30s %10.0f %10.0f %10.0f %8.0f %10.0f  %s%n", r[0], f[0], a[0], p[0], p[1], p[2], win ? "agent ahead" : "FIXED AHEAD"));
        }
        out.append(String.format("agent ahead of the naive bot in %d of %d regimes%n", wins, regimes.length));
        System.out.print(out);
        if (args.length > 0) { Files.createDirectories(Paths.get(args[0])); Files.write(Paths.get(args[0], "robustness.txt"), out.toString().getBytes()); }
    }
    private Sweep() { }
}
