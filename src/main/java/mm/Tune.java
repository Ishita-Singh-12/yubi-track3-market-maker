package mm;

import java.util.Random;
import java.util.function.Supplier;

/**
 * Random-search tuning of the protection parameters on TRAIN seeds, then check on separate HELD-OUT seeds.
 * Objective per config = mean over regimes of (mean PnL - 2 * mean max drawdown).
 */
public final class Tune {
    static AvellanedaStoikovStrategy.Params sample(Random r) {
        AvellanedaStoikovStrategy.Params p = new AvellanedaStoikovStrategy.Params();
        p.inventoryCap = Main.CAP;
        p.gamma = Math.exp(Math.log(0.002) + r.nextDouble() * (Math.log(0.05) - Math.log(0.002)));
        p.beta = 0.5 + r.nextDouble() * 2.5;
        p.kTox = 0.5 + r.nextDouble() * 3.0;
        p.kFlow = r.nextDouble() * 1.5;
        p.pauseSteps = 1 + r.nextInt(4);
        p.jumpSigmas = 3 + r.nextDouble() * 4;
        p.toxAlpha = 0.05 + r.nextDouble() * 0.2;
        p.baseSize = 3 + r.nextInt(5);
        return p;
    }

    static String describe(AvellanedaStoikovStrategy.Params p) {
        return String.format("gamma=%.4f beta=%.2f kTox=%.2f kFlow=%.2f pause=%d jumpSigmas=%.2f toxAlpha=%.3f size=%d",
                p.gamma, p.beta, p.kTox, p.kFlow, p.pauseSteps, p.jumpSigmas, p.toxAlpha, p.baseSize);
    }

    /** Returns {meanPnl, meanDrawdown, minWorst} averaged over both regimes. */
    static double[] eval(AvellanedaStoikovStrategy.Params p, long seedStart, int n, int steps) {
        double pnl = 0, dd = 0, worst = Double.MAX_VALUE;
        SimConfig[] cfgs = {new SimConfig(), new SimConfig().stressed()};
        for (SimConfig c : cfgs) {
            c.steps = steps;
            Simulator sim = new Simulator(c, true, Main.CAP);
            for (int i = 0; i < n; i++) {
                AvellanedaStoikovStrategy.Params q = copy(p);
                SimResult r = sim.run(new AvellanedaStoikovStrategy(q), seedStart + i);
                pnl += r.finalPnl / n / cfgs.length;
                dd += r.maxDrawdown / n / cfgs.length;
                worst = Math.min(worst, r.finalPnl);
            }
        }
        return new double[]{pnl, dd, worst};
    }

    static AvellanedaStoikovStrategy.Params copy(AvellanedaStoikovStrategy.Params p) {
        AvellanedaStoikovStrategy.Params q = new AvellanedaStoikovStrategy.Params();
        q.gamma = p.gamma; q.k = p.k; q.baseSize = p.baseSize; q.inventoryCap = p.inventoryCap; q.lossLimit = p.lossLimit;
        q.beta = p.beta; q.kTox = p.kTox; q.kFlow = p.kFlow; q.markoutHorizon = p.markoutHorizon; q.toxAlpha = p.toxAlpha;
        q.volAlpha = p.volAlpha; q.minVar = p.minVar; q.horizon = p.horizon; q.pauseSteps = p.pauseSteps;
        q.jumpSigmas = p.jumpSigmas; q.toxDecay = p.toxDecay; q.maxToxHalf = p.maxToxHalf; q.flowScale = p.flowScale; q.useToxicityLayer = p.useToxicityLayer;
        return q;
    }

    public static void main(String[] args) {
        int configs = args.length > 0 ? Integer.parseInt(args[0]) : 60;
        Random r = new Random(12345);
        AvellanedaStoikovStrategy.Params def = new AvellanedaStoikovStrategy.Params();
        def.inventoryCap = Main.CAP;
        long trainSeed = 20000, heldSeed = 30000;
        int trainN = 12, heldN = 40, steps = 10000;
        System.out.println("TRAIN seeds " + trainSeed + "+" + trainN + ", HELD-OUT seeds " + heldSeed + "+" + heldN + ", " + steps + " steps");
        double[] d = eval(def, trainSeed, trainN, steps);
        double bestScore = d[0] - 2.0 * d[1];
        AvellanedaStoikovStrategy.Params best = def;
        System.out.printf("default: train pnl %.0f dd %.0f score %.0f%n", d[0], d[1], bestScore);
        for (int i = 0; i < configs; i++) {
            AvellanedaStoikovStrategy.Params p = sample(r);
            double[] e = eval(p, trainSeed, trainN, steps);
            double score = e[0] - 2.0 * e[1];
            if (score > bestScore) { bestScore = score; best = p; System.out.printf("new best #%d score %.0f (pnl %.0f dd %.0f) %s%n", i, score, e[0], e[1], describe(p)); }
        }
        double[] hd = eval(def, heldSeed, heldN, steps), hb = eval(best, heldSeed, heldN, steps);
        System.out.printf("HELD-OUT default: pnl %.0f dd %.0f worst %.0f%n", hd[0], hd[1], hd[2]);
        System.out.printf("HELD-OUT tuned  : pnl %.0f dd %.0f worst %.0f   %s%n", hb[0], hb[1], hb[2], describe(best));
    }

    private Tune() { }
}
