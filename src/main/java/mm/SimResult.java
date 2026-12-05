package mm;

public final class SimResult {
    public String strategy;
    public long seed;
    public int steps;
    public double[] pnl;      // marked to mid, per step
    public double[] truePnl;  // marked to hidden fundamental
    public int[] inventory;
    public double[] mid;
    public double finalPnl;
    public double finalTruePnl;
    public double maxDrawdown;
    public int maxAbsInventory;
    public double meanAbsInventory;
    public int fills;
    public int fillVolume;
    public int fillsVsInformed;
    public int volumeVsInformed;
    public double sharpe;     // per-step mean / std of pnl increments, annualisation not applied
    public double spreadCaptured; // sum of edge (price vs mid at fill) over all noise-flow fills
    public double adverseCost;    // same, over informed fills (negative = loss)
    public boolean halted;
    // markout: price move against/for us H steps after each fill, volume weighted, per counterparty type
    public double informedMarkoutSum, noiseMarkoutSum;
    public long informedMarkoutVol, noiseMarkoutVol;

    public double informedMarkoutPerUnit() { return informedMarkoutVol == 0 ? 0 : informedMarkoutSum / informedMarkoutVol; }
    public double noiseMarkoutPerUnit() { return noiseMarkoutVol == 0 ? 0 : noiseMarkoutSum / noiseMarkoutVol; }
}
