package com.deltaproto.deltagerber.spec;

import com.deltaproto.deltagerber.Beta;
import com.deltaproto.deltagerber.classify.LayerFunction;
import com.deltaproto.deltagerber.classify.LayerSide;
import com.deltaproto.deltagerber.dfm.AnnularRing;
import com.deltaproto.deltagerber.dfm.AnnularRingPolicy;
import com.deltaproto.deltagerber.dfm.AnnularRingResult;
import com.deltaproto.deltagerber.dfm.HoleSpacingResult;
import com.deltaproto.deltagerber.dfm.ViaInPadGroup;
import com.deltaproto.deltagerber.dfm.ViaInPadPolicy;
import com.deltaproto.deltagerber.dfm.ViaInPadResult;
import com.deltaproto.deltagerber.dfm.ViaInPadSummary;
import com.deltaproto.deltagerber.dfm.ViaInPadVerdict;
import com.deltaproto.deltagerber.model.gerber.BoundingBox;
import com.deltaproto.deltagerber.model.gerber.FormatSpec;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * What a set of Gerber and drill files says the bare board is: its size, its stack-up, the
 * processes it needs, and the two tolerances that drive fabrication cost — narrowest track and
 * smallest drill.
 *
 * <p>Every field is what the <em>files</em> claim, never what anyone ordered. A field is null when
 * the set does not answer that question, so a caller can tell "the files say no soldermask" (
 * {@link BoardSide#NONE}) from "the files do not say" (null).
 */
public final class BoardSpecification {

    /**
     * Layers that bound the board when no outline file is present. A drill file is excluded
     * deliberately: holes sit inside the board, never at its edge, so drills would understate the
     * size. Fabrication drawings are excluded because their dimension lines and title blocks sit
     * outside the board and would overstate it.
     */
    private static final Set<LayerFunction> SIZE_LAYERS = EnumSet.of(
            LayerFunction.COPPER,
            LayerFunction.SILKSCREEN,
            LayerFunction.SOLDERMASK,
            LayerFunction.PASTE,
            LayerFunction.OUTLINE);

    /**
     * The layers whose coordinate format is the board's. Documentation is left out and so is a file
     * nothing recognised: KiCad plots its drill map in a coarser format than the artwork it
     * documents, and a fab drawing that disagrees with the board is not a mismatch anyone need fix.
     */
    private static final Set<LayerFunction> ARTWORK_LAYERS = EnumSet.of(
            LayerFunction.COPPER,
            LayerFunction.SILKSCREEN,
            LayerFunction.SOLDERMASK,
            LayerFunction.PASTE,
            LayerFunction.OUTLINE,
            LayerFunction.ROUT,
            LayerFunction.SCORE);

    private final Double sizeXMm;
    private final Double sizeYMm;
    private final BoundingBox bounds;
    private final Integer copperLayerCount;
    private final BoardSide solderMaskSide;
    private final BoardSide silkscreenSide;
    private final BoardSide stencilSide;
    private final Double minTrackWidthUm;
    private final Double minDrillDiameterMm;
    private final Double minSlotWidthMm;
    private final Double minClearanceMm;
    private final Double minConductorWidthUm;
    private final boolean hasDrill;
    private final boolean hasCopper;
    private final boolean hasOutline;
    private final ViaInPadResult viaInPad;
    private final AnnularRingResult annularRing;
    private final HoleSpacingResult holeSpacing;
    private final BoardStack stack;
    private final List<AnalyzedLayer> layers;
    private final int setCount;
    private final List<AnalyzedLayer> supersededLayers;

    private BoardSpecification(Double sizeXMm, Double sizeYMm, BoundingBox bounds, Integer copperLayerCount,
                               BoardSide solderMaskSide, BoardSide silkscreenSide, BoardSide stencilSide,
                               Double minTrackWidthUm, Double minDrillDiameterMm, Double minSlotWidthMm,
                               Double minClearanceMm, Double minConductorWidthUm,
                               boolean hasDrill, boolean hasCopper, boolean hasOutline,
                               ViaInPadResult viaInPad, AnnularRingResult annularRing,
                               HoleSpacingResult holeSpacing, BoardStack stack, List<AnalyzedLayer> layers,
                               int setCount, List<AnalyzedLayer> supersededLayers) {
        this.setCount = setCount;
        this.supersededLayers = supersededLayers;
        this.holeSpacing = holeSpacing;
        this.sizeXMm = sizeXMm;
        this.sizeYMm = sizeYMm;
        this.bounds = bounds;
        this.copperLayerCount = copperLayerCount;
        this.solderMaskSide = solderMaskSide;
        this.silkscreenSide = silkscreenSide;
        this.stencilSide = stencilSide;
        this.minTrackWidthUm = minTrackWidthUm;
        this.minDrillDiameterMm = minDrillDiameterMm;
        this.minSlotWidthMm = minSlotWidthMm;
        this.minClearanceMm = minClearanceMm;
        this.minConductorWidthUm = minConductorWidthUm;
        this.hasDrill = hasDrill;
        this.hasCopper = hasCopper;
        this.hasOutline = hasOutline;
        this.viaInPad = viaInPad;
        this.annularRing = annularRing;
        this.stack = stack;
        this.layers = layers;
    }

    /**
     * Derive the board specification from already-measured layers.
     *
     * <p>Separate from {@link PcbAnalyzer#analyze} so a caller that persisted its measurements can
     * re-derive the specification without the files. Via-in-pad is a geometric relationship between
     * two layers, not a per-layer measurement, so it cannot be re-derived here — it is left
     * {@linkplain #hasViaInPad() unknown}; use {@link #from(List, ViaInPadResult)} to supply it.
     * The stack is {@linkplain #getStack() estimated} from the layers for the same reason: only a
     * job file or an IPC-2581 file states the real one, so pass a stored one to
     * {@link #from(List, ViaInPadResult, BoardStack)}.
     */
    public static BoardSpecification from(List<AnalyzedLayer> layers) {
        return from(layers, null, null, null);
    }

    /**
     * As {@link #from(List)}, but with a {@link ViaInPadResult} the caller detected separately (
     * {@link PcbAnalyzer} runs it during analysis; a caller re-deriving from persisted data can pass
     * a stored result). A {@code null} result leaves via-in-pad {@linkplain #hasViaInPad() unknown}.
     */
    public static BoardSpecification from(List<AnalyzedLayer> layers, ViaInPadResult viaInPad) {
        return from(layers, viaInPad, null, null);
    }

    /**
     * As {@link #from(List, ViaInPadResult)}, with the physical stack the caller already has —
     * {@link BoardStack#from(com.deltaproto.deltagerber.model.gerber.GerberJobDocument) read} from
     * a job file, {@link BoardStack#from(com.deltaproto.deltagerber.model.ipc2581.Ipc2581StackupDocument)
     * from an IPC-2581 file}, or {@link BoardStack#of stored} and being re-derived.
     *
     * <p>The two halves of a stack are resolved separately, because a file may state one without
     * the other. Layers are {@linkplain BoardStack#estimate estimated} from {@code layers} when the
     * stack has none — what every set without a job file gets. A stated
     * {@linkplain BoardStack#getBoardThicknessPm() board thickness} is kept either way, so a file
     * that gives a total and no stack-up still yields the total.
     */
    public static BoardSpecification from(List<AnalyzedLayer> layers, ViaInPadResult viaInPad,
                                          BoardStack stack) {
        return from(layers, viaInPad, stack, null);
    }

    /**
     * As {@link #from(List, ViaInPadResult, BoardStack)}, with the annular rings the caller measured
     * separately ({@link PcbAnalyzer} runs the check during analysis). Like via-in-pad it correlates
     * two layers and cannot be re-derived from per-layer measurements, so a {@code null} result
     * leaves {@link #getMinAnnularRingMm()} unknown.
     */
    public static BoardSpecification from(List<AnalyzedLayer> layers, ViaInPadResult viaInPad,
                                          BoardStack stack, AnnularRingResult annularRing) {
        return from(layers, viaInPad, stack, annularRing, null);
    }

    /**
     * As {@link #from(List, ViaInPadResult, BoardStack, AnnularRingResult)}, with the hole-to-hole
     * spacing the caller measured over the drill program. It spans every drill file of the set, so
     * like the annular ring it cannot be re-derived from per-layer measurements.
     */
    public static BoardSpecification from(List<AnalyzedLayer> layers, ViaInPadResult viaInPad,
                                          BoardStack stack, AnnularRingResult annularRing,
                                          HoleSpacingResult holeSpacing) {
        List<AnalyzedLayer> all = layers == null ? List.of() : List.copyOf(layers);
        // An upload holding the board twice is reduced from one copy of it: see DuplicateSets.
        DuplicateSets sets = DuplicateSets.of(all);
        List<AnalyzedLayer> safe = all;
        List<AnalyzedLayer> superseded = List.of();
        if (sets.found()) {
            List<AnalyzedLayer> kept = new java.util.ArrayList<>(all.size());
            List<AnalyzedLayer> dropped = new java.util.ArrayList<>();
            for (int i = 0; i < all.size(); i++) {
                (sets.isSuperseded(i) ? dropped : kept).add(all.get(i));
            }
            safe = List.copyOf(kept);
            superseded = List.copyOf(dropped);
        }
        BoardStack given = stack == null ? BoardStack.empty() : stack;
        BoardStack resolvedStack = given.getEntries().isEmpty()
                ? BoardStack.of(BoardStack.estimate(safe).getEntries(), given.getBoardThicknessPm())
                : given;
        BoundingBox bounds = boardBounds(safe);
        boolean empty = safe.isEmpty();

        return new BoardSpecification(
                bounds == null ? null : bounds.getWidth(),
                bounds == null ? null : bounds.getHeight(),
                bounds,
                copperLayerCount(safe),
                empty ? null : sideOf(safe, LayerFunction.SOLDERMASK, false),
                empty ? null : sideOf(safe, LayerFunction.SILKSCREEN, false),
                empty ? null : sideOf(safe, LayerFunction.PASTE, true),
                min(safe, AnalyzedLayer::getMinTrackWidthUm),
                min(safe, AnalyzedLayer::getMinDrillDiameterMm),
                min(safe, AnalyzedLayer::getMinSlotWidthMm),
                min(safe, AnalyzedLayer::getMinClearanceMm),
                min(safe, AnalyzedLayer::getMinConductorWidthUm),
                safe.stream().anyMatch(l -> l.getFunction().isDrill()),
                safe.stream().anyMatch(l -> l.getFunction().isCopper()),
                safe.stream().anyMatch(l -> l.getFunction() == LayerFunction.OUTLINE),
                viaInPad, annularRing, holeSpacing, resolvedStack, all, sets.count(), superseded);
    }

    /**
     * The board rectangle: the outline layer when the set has one, otherwise the extent of the
     * artwork that must sit on copper.
     *
     * <p>An outline that parsed but drew nothing measures zero and is ignored, so a set that ships
     * an empty {@code .GKO} still gets a size.
     */
    private static BoundingBox boardBounds(List<AnalyzedLayer> layers) {
        BoundingBox outline = union(layers, l -> l.getFunction() == LayerFunction.OUTLINE);
        if (outline != null && outline.getWidth() > 0 && outline.getHeight() > 0) {
            return outline;
        }
        return union(layers, l -> SIZE_LAYERS.contains(l.getFunction()));
    }

    private static BoundingBox union(List<AnalyzedLayer> layers, java.util.function.Predicate<AnalyzedLayer> include) {
        BoundingBox union = new BoundingBox();
        for (AnalyzedLayer layer : layers) {
            if (include.test(layer)) {
                union.include(layer.getBounds());
            }
        }
        return union.isValid() ? union : null;
    }

    private static Integer copperLayerCount(List<AnalyzedLayer> layers) {
        long count = layers.stream().filter(l -> l.getFunction().isCopper()).count();
        return count > 0 ? (int) count : null;
    }

    /**
     * Which sides carry {@code function}. When {@code requireGeometry}, a layer only counts if it
     * actually draws something — the rule for solder paste, where an empty paste layer means no
     * stencil is needed for that side.
     */
    private static BoardSide sideOf(List<AnalyzedLayer> layers, LayerFunction function, boolean requireGeometry) {
        boolean top = false;
        boolean bottom = false;
        for (AnalyzedLayer layer : layers) {
            if (layer.getFunction() != function) {
                continue;
            }
            if (requireGeometry && !Boolean.TRUE.equals(layer.getHasGeometry())) {
                continue;
            }
            top |= layer.getSide() == LayerSide.TOP;
            bottom |= layer.getSide() == LayerSide.BOTTOM;
        }
        return BoardSide.of(top, bottom);
    }

    private static Double min(List<AnalyzedLayer> layers, java.util.function.Function<AnalyzedLayer, Double> value) {
        return layers.stream().map(value).filter(java.util.Objects::nonNull).min(Double::compare).orElse(null);
    }

    /** Board width in millimetres, or null when the set has no measurable geometry. */
    public Double getSizeXMm() {
        return sizeXMm;
    }

    /** Board height in millimetres, or null when the set has no measurable geometry. */
    public Double getSizeYMm() {
        return sizeYMm;
    }

    /**
     * The board rectangle in millimetres, in the files' own coordinate space — the origin is
     * wherever the CAD tool put it, so this is not necessarily anchored at (0,0). Null when the
     * set has no measurable geometry.
     */
    public BoundingBox getBounds() {
        return bounds;
    }

    /**
     * Number of copper layers found, or null when there are none. An upload that holds the board
     * more than once ({@link #getSetCount()}) counts the layers of one copy.
     */
    public Integer getCopperLayerCount() {
        return copperLayerCount;
    }

    /** Sides carrying soldermask; null when the set has no files at all. */
    public BoardSide getSolderMaskSide() {
        return solderMaskSide;
    }

    /** Sides carrying silkscreen; null when the set has no files at all. */
    public BoardSide getSilkscreenSide() {
        return silkscreenSide;
    }

    /** Sides needing an SMD stencil — paste layers that actually carry pads. Null when no files. */
    public BoardSide getStencilSide() {
        return stencilSide;
    }

    /** Narrowest track across all copper layers, in micrometres; null when no track was measured. */
    public Double getMinTrackWidthUm() {
        return minTrackWidthUm;
    }

    /** Smallest drill across all drill layers, in millimetres; null when no drill was measured. */
    public Double getMinDrillDiameterMm() {
        return minDrillDiameterMm;
    }

    /**
     * Narrowest slot across all drill layers, in millimetres — the smallest router bit the
     * program mills a G85 slot with. Null when no file mills a slot. Separate from
     * {@link #getMinDrillDiameterMm()} because a fabricator's limit for a milled slot (typically
     * 1 mm) is not its limit for a drilled hole.
     */
    public Double getMinSlotWidthMm() {
        return minSlotWidthMm;
    }

    /**
     * Tightest gap between two nets on any copper layer, in millimetres, measured from the geometry
     * — the minimum spacing a fabricator's capability table is checked against. Null when no copper
     * layer was measured, or when no layer carries two nets to measure between: the check looks as
     * far as the board, so null never means "merely wide". Per layer, with the nets and the place,
     * on {@link AnalyzedLayer#getClearance()}.
     *
     * <p><b>Beta.</b> Measured and tested, but not yet checked against an independent DFM tool on
     * real boards; treat as advisory until the {@link Beta} mark comes off.
     */
    @Beta("not yet validated against an external DFM tool")
    public Double getMinClearanceMm() {
        return minClearanceMm;
    }

    /**
     * Narrowest copper on any layer, in micrometres, measured from the geometry: strokes of any
     * aperture shape and the necks of pours. {@link #getMinTrackWidthUm()} is the quote-form figure
     * read from the aperture table; this is what the copper actually does, and a board that quotes
     * as 150 µm but necks to 100 µm in a pour is what the difference is for. Null when no copper
     * layer was measured. Detail on {@link AnalyzedLayer#getConductorWidth()}.
     *
     * <p><b>Beta.</b> Measured and tested, but not yet checked against an independent DFM tool on
     * real boards; treat as advisory until the {@link Beta} mark comes off.
     */
    @Beta("not yet validated against an external DFM tool")
    public Double getMinConductorWidthUm() {
        return minConductorWidthUm;
    }

    /**
     * Copper nearest the board's edge on any layer, in millimetres — the "copper to board edge"
     * line of a capability table, usually 0.2–0.3 mm for a routed edge. Null when no copper layer
     * was measured against an outline. Per layer on {@link AnalyzedLayer#getEdgeClearance()}.
     */
    @Beta("validated against HQDFM on one board")
    public Double getMinEdgeClearanceMm() {
        return min(boardLayers(), AnalyzedLayer::getMinEdgeClearanceMm);
    }

    /**
     * Tightest gap between a hole's wall and copper it must not touch, on any layer, in millimetres
     * — the "hole to copper" line of a capability table, usually 0.2–0.25 mm. Null when the set has
     * no drill, or no layer has copper of another net for a hole to be measured against. Per layer
     * on {@link AnalyzedLayer#getDrillClearance()}.
     */
    @Beta("validated against HQDFM on one board")
    public Double getMinDrillClearanceMm() {
        return min(boardLayers(), AnalyzedLayer::getMinDrillClearanceMm);
    }

    /**
     * Hole-to-hole spacing over the whole drill program, or null — "not determined" — when the set
     * has no drill or was rebuilt from per-layer measurements without one passed in.
     */
    @Beta("validated against HQDFM on one board")
    public HoleSpacingResult getHoleSpacing() {
        return holeSpacing;
    }

    /** The least laminate between two drilled holes in millimetres, or null — see {@link #getHoleSpacing()}. */
    @Beta("validated against HQDFM on one board")
    public Double getMinHoleSpacingMm() {
        return holeSpacing == null ? null : holeSpacing.getMinMm();
    }

    /**
     * Pieces of copper nothing connects to, over every copper layer — see
     * {@link com.deltaproto.deltagerber.dfm.FloatingCopperDetector}. Null when no layer was checked
     * (the set has no drill, or the layers were re-created from persisted figures). Per layer, with
     * the positions, on {@link AnalyzedLayer#getFloatingCopper()}.
     */
    @Beta("validated against HQDFM on two boards; see issue #11")
    public Integer getFloatingCopperCount() {
        Integer total = null;
        for (AnalyzedLayer layer : boardLayers()) {
            if (layer.getFloatingCopper() != null) {
                total = (total == null ? 0 : total) + layer.getFloatingCopper().getCount();
            }
        }
        return total;
    }

    /** True when the set contains an NC drill file. */
    public boolean hasDrill() {
        return hasDrill;
    }

    /** True when the set contains at least one copper layer. */
    public boolean hasCopper() {
        return hasCopper;
    }

    /** True when the set contains a board outline layer. */
    public boolean hasOutline() {
        return hasOutline;
    }

    /**
     * Whether the board has any via in pad — a drilled hole inside a surface-mount pad. {@code null}
     * when it could not be determined: the set has no paste layer, no drill, or was re-derived from
     * persisted layer measurements without re-running detection. See {@link #getViaInPad()} for the
     * detail.
     *
     * <p>This is the geometric fact, not the process verdict: a via field under a QFN heat pad
     * answers {@code TRUE} here and still needs no via fill. Quote off
     * {@link #requiresFilledAndCappedVias()}.
     */
    public Boolean hasViaInPad() {
        return viaInPad == null ? null : viaInPad.hasViaInPad();
    }

    /**
     * How many vias in pad were found — distinct hole locations, so a stacked microvia or a hole two
     * drill files both carry counts once; 0 when there are none or it was not determined.
     */
    public int getViaInPadCount() {
        return viaInPad == null ? 0 : viaInPad.getCount();
    }

    /**
     * Which side(s) carry a via in pad, or {@link BoardSide#NONE} when there are none. {@code null}
     * when via-in-pad was not determined (see {@link #hasViaInPad()}).
     */
    public BoardSide getViaInPadSide() {
        return viaInPad == null ? null : BoardSide.of(viaInPad.isOnTop(), viaInPad.isOnBottom());
    }

    /**
     * Whether any via in pad actually forces a filled-and-capped via process (IPC-4761 Type VII),
     * which raises fabrication cost and lead time. {@code null} when via-in-pad was not determined
     * (see {@link #hasViaInPad()}).
     *
     * <p>It is {@code FALSE} while {@link #hasViaInPad()} is {@code TRUE} whenever every offending
     * pad is judged thermal — a via field, or a land large enough relative to its holes that the
     * paste it carries survives what drains away. {@link ViaInPadGroup} holds the per-pad evidence
     * and {@link ViaInPadPolicy} the thresholds; use
     * {@link #requiresFilledAndCappedVias(ViaInPadPolicy)} to apply your own.
     */
    public Boolean requiresFilledAndCappedVias() {
        return requiresFilledAndCappedVias(ViaInPadPolicy.DEFAULT);
    }

    /** As {@link #requiresFilledAndCappedVias()}, judged by {@code policy}. */
    public Boolean requiresFilledAndCappedVias(ViaInPadPolicy policy) {
        return viaInPad == null ? null : viaInPad.requiresFilledAndCapped(policy);
    }

    /**
     * The evidence behind {@link #requiresFilledAndCappedVias()}: pads with a hole, how many are
     * thermal and how many need fill, and the pads needing fill grouped by identical pad with their
     * paste file and locations. {@code null} when via-in-pad was not determined. See
     * {@link ViaInPadSummary}.
     */
    public ViaInPadSummary getViaInPadSummary() {
        return viaInPad == null ? null : viaInPad.summarize();
    }

    /**
     * The three-way via-in-pad answer — {@link ViaInPadVerdict#NO_FILL}, {@link ViaInPadVerdict#REVIEW}
     * (a non-thermal pad, but no array of small lands) or {@link ViaInPadVerdict#FILL} — or {@code null}
     * when via-in-pad was not determined. {@link #requiresFilledAndCappedVias()} stays the strict
     * boolean; see {@link ViaInPadSummary#getVerdict()}.
     */
    public ViaInPadVerdict getViaInPadVerdict() {
        return getViaInPadVerdict(ViaInPadPolicy.DEFAULT);
    }

    /** As {@link #getViaInPadVerdict()}, judged by {@code policy}. */
    public ViaInPadVerdict getViaInPadVerdict(ViaInPadPolicy policy) {
        return viaInPad == null ? null : viaInPad.summarize(policy, 0).getVerdict();
    }

    /** As {@link #getViaInPadSummary()}, judged by {@code policy} and listing up to {@code maxKinds} kinds of fill pad. */
    public ViaInPadSummary getViaInPadSummary(ViaInPadPolicy policy, int maxKinds) {
        return viaInPad == null ? null : viaInPad.summarize(policy, maxKinds);
    }

    /**
     * The vias in pad grouped by the pad they sit in, each with its area, via count and hole
     * diameter — empty when there are none or via-in-pad was not determined.
     */
    public List<ViaInPadGroup> getViaInPadGroups() {
        return viaInPad == null ? List.of() : viaInPad.getGroups();
    }

    /**
     * The full via-in-pad detection result (every offending hole, and the pads they sit in), or
     * {@code null} when detection was not run for this specification.
     */
    public ViaInPadResult getViaInPad() {
        return viaInPad;
    }

    /**
     * The board's tightest <em>annular ring</em> in millimetres — the copper left between the wall
     * of a drilled hole and the edge of its pad, at its worst on the whole board. This is the
     * "min annular ring" line on a fabricator's capability table.
     *
     * <p>{@code null} when it could not be determined: the set has no copper, no drill, or was
     * re-derived from persisted layer measurements without re-running the check (the ring is a
     * relationship between the drill program and the copper, not a per-layer measurement). Also
     * {@code null} when nothing could be measured — every hole is non-plated, or none found a pad.
     *
     * <p>Negative means a hole breaks out of its pad. Non-plated holes are not measured at all:
     * they have no barrel to connect, so they need no ring. See {@link #getAnnularRing()} for the
     * per-hole and per-layer detail.
     */
    public Double getMinAnnularRingMm() {
        return annularRing == null ? null : annularRing.getMinRingMm();
    }

    /**
     * Whether every measured hole clears {@link AnnularRingPolicy#DEFAULT} — 0.15 mm, the standard
     * fabricator design rule. {@code null} when the ring was not determined (see
     * {@link #getMinAnnularRingMm()}).
     */
    public Boolean isAnnularRingWithinPolicy() {
        return isAnnularRingWithinPolicy(AnnularRingPolicy.DEFAULT);
    }

    /** As {@link #isAnnularRingWithinPolicy()}, judged by {@code policy}. */
    public Boolean isAnnularRingWithinPolicy(AnnularRingPolicy policy) {
        return annularRing == null ? null : annularRing.isWithinPolicy(policy);
    }

    /**
     * The holes whose ring is under {@link AnnularRingPolicy#DEFAULT} on some layer — empty when
     * there are none or the ring was not determined.
     */
    public List<AnnularRing> getAnnularRingViolations() {
        return annularRing == null ? List.of() : annularRing.getViolations();
    }

    /**
     * The full annular-ring result — every hole, its ring on every layer it has a pad on, and the
     * holes that have no pad at all. {@code null} when the check was not run for this
     * specification.
     */
    public AnnularRingResult getAnnularRing() {
        return annularRing;
    }

    /**
     * The board's physical build-up, from the top of the board down: copper, the dielectrics
     * between it, and the mask, legend and paste on the outside. Empty when the set has nothing
     * that occupies a z-position at all.
     *
     * <p>Read from the {@code MaterialStackup} of a Gerber job file when the set ships one — the
     * only place a Gerber set states its materials and their thicknesses. Otherwise every entry is
     * {@linkplain StackEntry#isEstimated() estimated}: the layers the set does have, in the right
     * order, with no dielectrics and no thicknesses. See {@link BoardStack}.
     */
    public List<StackEntry> getStack() {
        return stack.getEntries();
    }

    /** The stack and the board's thickness together, as one value. */
    public BoardStack getBoardStack() {
        return stack;
    }

    /**
     * The finished board's thickness in picometres, or {@code null} when nothing states one —
     * which is the common case, since no Gerber file carries a thickness.
     *
     * <p>The figure a Gerber job file, an IPC-2581 file or a stored stack declares; failing that,
     * the sum of the stack's own layers. Note that this is answered even when the stack itself is
     * {@linkplain #isStackEstimated() estimated}: an EAGLE job file states the board's thickness
     * and no stack-up at all, and an ODB++ archive's {@code .board_thickness} passed through
     * {@link BoardStack#of} behaves the same way.
     */
    public Long getBoardThicknessPm() {
        return stack.getBoardThicknessPm();
    }

    /** {@link #getBoardThicknessPm()} in millimetres, or null when nothing states one. */
    public Double getBoardThicknessMm() {
        return stack.getBoardThicknessMm();
    }

    /**
     * Whether {@link #getStack()} was synthesised from the artwork rather than read from a job
     * file's stack-up. {@code null} when the stack is empty, and so neither.
     */
    public Boolean isStackEstimated() {
        return stack.getEntries().isEmpty() ? null : stack.isEstimated();
    }

    /**
     * How the artwork writes its coordinates — digit format, zero suppression and the unit those
     * digits are in, which is what a fabricator means by "4:3". The format every artwork layer
     * that states one agrees on; {@code null} when none states one, and also when they disagree —
     * a set with two exports mixed into it, which {@link #getGerberFormats()} shows and
     * {@link #isFormatConsistent()} reports as {@code FALSE}.
     *
     * <p>The artwork is the copper, mask, silkscreen, paste, outline and routing layers. A drill
     * map, a fab drawing or a file nothing recognised is documentation and does not count: KiCad
     * plots its drill maps in 4:5 against 4:6 artwork, and that is not a mismatch to report. A set
     * where <em>nothing</em> was recognised as artwork falls back to every non-drill file, since
     * then the shortlist is the classifier's failure rather than the set's shape.
     */
    public FormatSpec getGerberFormat() {
        List<FormatSpec> formats = getGerberFormats();
        return formats.size() == 1 ? formats.get(0) : null;
    }

    /**
     * As {@link #getGerberFormat()}, for the drill program. Excellon rarely declares its format, so
     * this is often the one the parser assumed to read the file — {@link FormatSpec#declared()} is
     * false then, and a fab reading the same file may well assume differently.
     */
    public FormatSpec getDrillFormat() {
        List<FormatSpec> formats = getDrillFormats();
        return formats.size() == 1 ? formats.get(0) : null;
    }

    /**
     * Every distinct coordinate format the artwork layers state, in the order the files were given.
     * One entry is the healthy case; more than one means the set was assembled from more than one
     * export. Which layers count is set out in {@link #getGerberFormat()}. Empty when no artwork
     * layer states a format — including at
     * {@link AnalysisDepth#SPECIFICATION} depth, where a layer that cannot change the specification
     * is never parsed.
     */
    public List<FormatSpec> getGerberFormats() {
        return distinctFormats(false);
    }

    /** Every distinct coordinate format the drill files state. See {@link #getGerberFormats()}. */
    public List<FormatSpec> getDrillFormats() {
        return distinctFormats(true);
    }

    /**
     * Whether the set states one coordinate format throughout: every artwork layer writing its
     * numbers the same way, every drill file the same as every other, and the drill program in the
     * same unit as the artwork. {@code null} when fewer than two files state a format, so there is
     * nothing to compare.
     *
     * <p>Digits are compared within the artwork and within the drill program, but not between them:
     * a drill file legitimately states fewer decimals than the artwork (KiCad writes 4:6 mm Gerbers
     * against a 3:3 mm drill) and holes are placed on a coarser grid than traces anyway. A
     * <em>unit</em> mismatch is the one that matters — an inch drill against metric artwork is what
     * fabricators ask you to fix, and what a CAM operator can silently get wrong.
     */
    public Boolean isFormatConsistent() {
        List<FormatSpec> artwork = formats(false);
        List<FormatSpec> drill = formats(true);
        if (artwork.size() + drill.size() < 2) {
            return null;
        }
        if (!allAgree(artwork) || !allAgree(drill)) {
            return false;
        }
        return artwork.isEmpty() || drill.isEmpty()
                || artwork.get(0).unit() == drill.get(0).unit();
    }

    private static boolean allAgree(List<FormatSpec> formats) {
        return formats.isEmpty() || formats.stream().allMatch(f -> f.sameFormatAs(formats.get(0)));
    }

    /**
     * The stated formats of the set's drill files, or of its artwork.
     *
     * <p>When nothing was recognised as artwork every non-drill file is read instead: a set of
     * files named {@code top.gbr}, {@code l2.gbr} and so on classifies as fab drawings throughout,
     * and one format from the wrong shortlist beats no answer at all. It only degrades to the
     * unfiltered reading, never to a wrong one.
     */
    private List<FormatSpec> formats(boolean drill) {
        if (drill) {
            return statedFormats(l -> l.getFunction().isDrill());
        }
        List<FormatSpec> artwork = statedFormats(l -> ARTWORK_LAYERS.contains(l.getFunction()));
        return artwork.isEmpty() ? statedFormats(l -> !l.getFunction().isDrill()) : artwork;
    }

    private List<FormatSpec> statedFormats(java.util.function.Predicate<AnalyzedLayer> include) {
        return boardLayers().stream()
                .filter(include)
                .map(AnalyzedLayer::getFormatSpec)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    /**
     * As {@link #formats}, with files that write their numbers the same way collapsed to one entry.
     * Not {@code distinct()}: two files agree on a format whether or not both
     * {@linkplain FormatSpec#declared() declared} it.
     */
    private List<FormatSpec> distinctFormats(boolean drill) {
        List<FormatSpec> distinct = new java.util.ArrayList<>();
        for (FormatSpec format : formats(drill)) {
            if (distinct.stream().noneMatch(format::sameFormatAs)) {
                distinct.add(format);
            }
        }
        return List.copyOf(distinct);
    }

    /** Every analysed file, in the order given — {@linkplain #getSupersededLayers() superseded} ones included. */
    public List<AnalyzedLayer> getLayers() {
        return layers;
    }

    /** The files every figure here is taken from: all of them, less the superseded copies. */
    private List<AnalyzedLayer> boardLayers() {
        if (supersededLayers.isEmpty()) {
            return layers;
        }
        java.util.Set<AnalyzedLayer> dropped = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        dropped.addAll(supersededLayers);
        return layers.stream().filter(l -> !dropped.contains(l)).toList();
    }

    /**
     * How many copies of the board the upload holds: 1 for an ordinary set, 2 when, say, Altium's
     * {@code Gerber/} and {@code GerberX2/} folders were zipped together. See {@link DuplicateSets}.
     */
    public int getSetCount() {
        return setCount;
    }

    /** True when the upload holds the board more than once. */
    public boolean hasDuplicateSets() {
        return setCount > 1;
    }

    /**
     * The files left out of every figure here because they are a second copy of a layer the board
     * already has. Empty for an ordinary set. They are still listed in {@link #getLayers()}.
     */
    public List<AnalyzedLayer> getSupersededLayers() {
        return supersededLayers;
    }

    @Override
    public String toString() {
        return String.format("BoardSpecification[%s x %s mm, %s copper layers, %s mm thick, "
                        + "minTrack=%sum, minDrill=%smm, minClearance=%smm, minConductor=%sum]",
                sizeXMm, sizeYMm, copperLayerCount, getBoardThicknessMm(), minTrackWidthUm,
                minDrillDiameterMm, minClearanceMm, minConductorWidthUm);
    }
}
