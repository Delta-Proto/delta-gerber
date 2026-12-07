package com.deltaproto.deltagerber.dfm;

import java.util.Locale;

/**
 * The thresholds that decide whether a pad full of vias is a <em>thermal</em> pad — one where the
 * holes can be left open — or a land that forces a filled-and-capped via process.
 *
 * <p>Finding a hole inside a paste opening is a geometric fact; deciding whether the fabricator has
 * to plug it is a judgement, and this is where that judgement lives. Two signals separate the two
 * cases, and either one on its own is enough:
 *
 * <ul>
 *   <li><strong>Several vias in one pad</strong> ({@link #getMinViasForThermal()}). Nobody puts an
 *       array of vias in a signal land — a via field only ever appears under a heat-spreader pad,
 *       so the pad is thermal by construction.</li>
 *   <li><strong>A pad far larger than its hole</strong> ({@link #getMinPadToViaAreaRatio()}, with an
 *       absolute floor from {@link #getMinThermalPadAreaMm2()}). A big land carries enough paste
 *       that what wicks down the barrel does not starve the joint; a small land does not, and its
 *       via has to be capped.</li>
 * </ul>
 *
 * <p>The defaults ({@link #DEFAULT}) are 2 vias, 25× the hole area and 2.0 mm². For a 0.3 mm via
 * (0.071 mm² of hole) that puts the cut at a 2 mm² land: a QFN/DFN thermal pad clears it, while an
 * SOIC land (~0.9 mm²) or an 0805/1206 land (~1.9 mm²) does not.
 *
 * <p>A pad that is not thermal has an open hole worth looking at; it does not by itself make the
 * board a filled-and-capped board. That takes what a via-in-pad design actually looks like: an
 * <strong>array of small lands</strong>, each with its own via — a BGA or fine-pitch footprint
 * fanned out through its pads. {@link #isFillLandArray(double, int)} is that test: at least
 * {@link #getMinFillLands()} identical pads of at most {@link #getMaxFillLandAreaMm2()} (defaults 4
 * pads, 0.35 mm² — a ⌀0.65 mm ball land). A board with such an array is
 * {@link ViaInPadVerdict#FILL}; a board whose only non-thermal pads are a stray via in a passive's
 * land, or a handful of mid-size pads, is a {@link ViaInPadVerdict#REVIEW}. In practice every board
 * of the second kind that a person looked at was built without via fill.
 *
 * <p>Fabricators disagree about where the lines sit, so construct your own instance to move them.
 */
public final class ViaInPadPolicy {

    /**
     * The default judgement: a pad is thermal with 2 vias in it, or at ≥ 2.0 mm² and ≥ 25× the hole
     * area; the board calls for fill when at least 4 identical non-thermal pads of ≤ 0.35 mm² each
     * carry a via.
     */
    public static final ViaInPadPolicy DEFAULT = new ViaInPadPolicy(2, 25.0, 2.0);

    /** Default for {@link #getMaxFillLandAreaMm2()}: a ⌀0.65 mm ball land. */
    public static final double DEFAULT_MAX_FILL_LAND_AREA_MM2 = 0.35;

    /** Default for {@link #getMinFillLands()}. */
    public static final int DEFAULT_MIN_FILL_LANDS = 4;

    /** How far below the thermal thresholds a pad may sit and still be called marginal. */
    public static final double MARGIN_FACTOR = 2.0;

    private final int minViasForThermal;
    private final double minPadToViaAreaRatio;
    private final double minThermalPadAreaMm2;
    private final double maxFillLandAreaMm2;
    private final int minFillLands;

    /**
     * @param minViasForThermal    how many vias in one pad make it thermal regardless of size (≥ 2;
     *                             set it impossibly high to switch this rule off)
     * @param minPadToViaAreaRatio how many times the total hole area the pad must be
     * @param minThermalPadAreaMm2 the absolute pad area, in mm², below which no pad is thermal —
     *                             without it a small hole would let a small land pass on ratio alone
     */
    public ViaInPadPolicy(int minViasForThermal, double minPadToViaAreaRatio,
                          double minThermalPadAreaMm2) {
        this(minViasForThermal, minPadToViaAreaRatio, minThermalPadAreaMm2,
                DEFAULT_MAX_FILL_LAND_AREA_MM2, DEFAULT_MIN_FILL_LANDS);
    }

    /**
     * As {@link #ViaInPadPolicy(int, double, double)}, with what makes a board call for fill.
     *
     * @param maxFillLandAreaMm2 the largest pad, in mm², that counts as a small land
     * @param minFillLands       how many identical small lands with a via make the board
     *                           {@link ViaInPadVerdict#FILL} (≥ 1; {@code 1} makes every small land
     *                           with a via a fill)
     */
    public ViaInPadPolicy(int minViasForThermal, double minPadToViaAreaRatio,
                          double minThermalPadAreaMm2, double maxFillLandAreaMm2, int minFillLands) {
        if (minViasForThermal < 2) {
            throw new IllegalArgumentException("minViasForThermal must be at least 2, was "
                    + minViasForThermal);   // 1 would call every via in pad thermal
        }
        if (minPadToViaAreaRatio < 0 || minThermalPadAreaMm2 < 0 || maxFillLandAreaMm2 < 0) {
            throw new IllegalArgumentException("thresholds must not be negative");
        }
        if (minFillLands < 1) {
            throw new IllegalArgumentException("minFillLands must be at least 1, was " + minFillLands);
        }
        this.minViasForThermal = minViasForThermal;
        this.minPadToViaAreaRatio = minPadToViaAreaRatio;
        this.minThermalPadAreaMm2 = minThermalPadAreaMm2;
        this.maxFillLandAreaMm2 = maxFillLandAreaMm2;
        this.minFillLands = minFillLands;
    }

    /** Vias in a single pad from which it counts as a via field, i.e. a thermal pad. */
    public int getMinViasForThermal() {
        return minViasForThermal;
    }

    /** How many times the combined hole area the pad must measure to be judged thermal. */
    public double getMinPadToViaAreaRatio() {
        return minPadToViaAreaRatio;
    }

    /** Pad area in mm² below which the ratio rule does not apply at all. */
    public double getMinThermalPadAreaMm2() {
        return minThermalPadAreaMm2;
    }

    /** The largest pad area, in mm², that counts as a small land. */
    public double getMaxFillLandAreaMm2() {
        return maxFillLandAreaMm2;
    }

    /** How many identical small lands with a via make the board a fill. */
    public int getMinFillLands() {
        return minFillLands;
    }

    /**
     * Whether a kind of non-thermal pad is an array of small lands with a via in each — the thing
     * that makes a board {@link ViaInPadVerdict#FILL}.
     *
     * @param padAreaMm2 area of one pad of the kind
     * @param padCount   how many identical pads of the kind carry a via
     */
    public boolean isFillLandArray(double padAreaMm2, int padCount) {
        return padAreaMm2 <= maxFillLandAreaMm2 && padCount >= minFillLands;
    }

    /**
     * Whether a non-thermal pad only just misses being thermal: its area is at least the area
     * floor and its pad-to-hole ratio at least the ratio threshold, each divided by
     * {@value #MARGIN_FACTOR}. A 1.35 mm² land with one ⌀0.3 mm via (ratio 19) is marginal under the
     * defaults; a 0.05 mm² ball land is not. Descriptive only — it does not decide the verdict.
     */
    public boolean isMarginal(double padAreaMm2, double padToViaAreaRatio) {
        return padAreaMm2 >= minThermalPadAreaMm2 / MARGIN_FACTOR
                && padToViaAreaRatio >= minPadToViaAreaRatio / MARGIN_FACTOR;
    }

    @Override
    public String toString() {
        return String.format(Locale.US,
                "ViaInPadPolicy[thermal: vias>=%d or (area>=%.2fmm2 and ratio>=%.1f); fill: >=%d pads of <=%.2fmm2]",
                minViasForThermal, minThermalPadAreaMm2, minPadToViaAreaRatio, minFillLands,
                maxFillLandAreaMm2);
    }
}
