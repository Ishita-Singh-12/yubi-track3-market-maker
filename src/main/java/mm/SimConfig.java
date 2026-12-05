package mm;

/** Parameters of the simulated market. All prices are in ticks. */
public final class SimConfig {
    public int steps = 20000;
    public int warmup = 50;
    public double startPrice = 10000;
    public double diffusionSigma = 0.3;   // ticks per step, random walk of the fundamental
    public double jumpProb = 0.01;        // chance per step that an information event is scheduled
    public int jumpMin = 6, jumpMax = 12; // jump size in ticks
    public int jumpLead = 3;              // steps the informed trader sees the jump ahead of the market
    public double informedProb = 0.9;     // chance per lead step that the informed trader fires
    public int informedSize = 4;
    public double noiseMarketProb = 0.6;
    public int noiseMaxSize = 4;
    public double bgLimitProb = 0.5;      // chance per side per step of a new background limit order
    public int bgMaxSize = 5;
    public int bgLifetime = 30;
    public double flowAlpha = 0.3;        // EWMA of signed market-order flow shown on the public tape

    public SimConfig copy() {
        SimConfig c = new SimConfig();
        c.steps = steps; c.warmup = warmup; c.startPrice = startPrice; c.diffusionSigma = diffusionSigma;
        c.jumpProb = jumpProb; c.jumpMin = jumpMin; c.jumpMax = jumpMax; c.jumpLead = jumpLead;
        c.informedProb = informedProb; c.informedSize = informedSize; c.noiseMarketProb = noiseMarketProb;
        c.noiseMaxSize = noiseMaxSize; c.bgLimitProb = bgLimitProb; c.bgMaxSize = bgMaxSize;
        c.bgLifetime = bgLifetime; c.flowAlpha = flowAlpha;
        return c;
    }

    /** Stress variant: more frequent and larger information events, more aggressive informed flow. */
    public SimConfig stressed() {
        SimConfig c = copy();
        c.jumpProb = jumpProb * 2.5;
        c.jumpMax = jumpMax + 6;
        c.diffusionSigma = diffusionSigma * 1.5;
        c.informedSize = informedSize + 2;
        return c;
    }
}
