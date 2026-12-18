package com.deltaproto.deltagerber.spec;

import com.deltaproto.deltagerber.classify.LayerClassification;
import com.deltaproto.deltagerber.classify.LayerFunction;
import com.deltaproto.deltagerber.classify.LayerSide;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An upload that holds the board more than once is one board, not a board with twice the layers.
 *
 * <p>Each case is the shape of a real upload — the file names and folders, with a synthetic
 * rectangle for content.
 */
class DuplicateSetsTest {

    /** A closed rectangle of {@code w × h} mm with its lower-left corner at {@code (x, y)}. */
    private static String rectangle(double x, double y, double w, double h) {
        return String.join("\n",
                "%FSLAX46Y46*%", "%MOMM*%", "%ADD10C,0.200000*%", "D10*",
                at(x, y) + "D02*", at(x + w, y) + "D01*", at(x + w, y + h) + "D01*",
                at(x, y + h) + "D01*", at(x, y) + "D01*", "M02*", "");
    }

    private static String at(double x, double y) {
        return String.format(Locale.ROOT, "X%dY%d", Math.round(x * 1e6), Math.round(y * 1e6));
    }

    private static final String DRILL = String.join("\n",
            "M48", "METRIC,TZ", "T01C0.300", "%", "T01", "X5.0Y5.0", "X10.0Y10.0", "M30", "");

    /** The files of a set, all drawing a 30 × 20 mm board at the given origin. */
    private static List<PcbFile> at(double x, double y, String... names) {
        List<PcbFile> files = new ArrayList<>();
        for (String name : names) {
            boolean drill = name.toLowerCase(Locale.ROOT).endsWith(".txt");
            files.add(PcbFile.of(name, drill ? DRILL : rectangle(x, y, 30, 20)));
        }
        return files;
    }

    private static BoardSpecification analyze(List<PcbFile> first, List<PcbFile> second) {
        List<PcbFile> files = new ArrayList<>(first);
        files.addAll(second);
        return new PcbAnalyzer().analyze(files);
    }

    private static List<String> superseded(BoardSpecification spec) {
        return spec.getSupersededLayers().stream().map(AnalyzedLayer::getFileName).toList();
    }

    @Test
    @DisplayName("Two export folders with different origins are one four-layer board of one size")
    void twoFoldersWithDifferentOrigins() {
        BoardSpecification spec = analyze(
                at(160, 90, "Gerber/board.GTL", "Gerber/board.G1", "Gerber/board.G2", "Gerber/board.GBL",
                        "Gerber/board.GTS", "Gerber/board.GBS", "Gerber/board.GM"),
                at(-15, -10, "GerberX2/board_Copper_Signal_Top.gbr", "GerberX2/board_Copper_Signal_1.gbr",
                        "GerberX2/board_Copper_Signal_2.gbr", "GerberX2/board_Copper_Signal_Bot.gbr",
                        "GerberX2/board_Soldermask_Top.gbr", "GerberX2/board_Soldermask_Bot.gbr",
                        "GerberX2/board_Profile.gbr", "GerberX2/board_Legend_Top.gbr"));

        assertEquals(2, spec.getSetCount());
        assertEquals(4, spec.getCopperLayerCount());
        // Not the 205 × 120 mm the two outlines span together.
        assertEquals(30.0, spec.getSizeXMm(), 1e-6);
        assertEquals(20.0, spec.getSizeYMm(), 1e-6);
        // The fuller set is the board; every file of the other is a copy.
        assertEquals(7, superseded(spec).size());
        assertTrue(superseded(spec).stream().allMatch(name -> name.startsWith("Gerber/")));
        assertEquals(15, spec.getLayers().size());
    }

    @Test
    @DisplayName("One project exported under two base names into one folder is a two-layer board")
    void twoBaseNamesInOneFolder() {
        BoardSpecification spec = analyze(
                at(0, 0, "board.GTL", "board.GBL", "board.GTS", "board.GBS", "board.GM1", "board-Plated.TXT"),
                at(0, 0, "board_rev2_2026-02-05.GTL", "board_rev2_2026-02-05.GBL", "board_rev2_2026-02-05.GTS",
                        "board_rev2_2026-02-05.GBS", "board_rev2_2026-02-05.GM1",
                        "board_rev2_2026-02-05-Plated.TXT"));

        assertEquals(2, spec.getSetCount());
        assertEquals(2, spec.getCopperLayerCount());
        // "board-Plated.TXT" is as close to one name as to the other, so it is shared, not a copy.
        assertEquals(List.of("board.GTL", "board.GBL", "board.GTS", "board.GBS", "board.GM1"), superseded(spec));
        assertTrue(spec.hasDrill());
        assertTrue(spec.hasOutline());
    }

    @Test
    @DisplayName("An RS-274X set and an X2 set side by side share the drill files neither name claims")
    void extensionSetBesideX2Set() {
        BoardSpecification spec = analyze(
                at(0, 0, "my pcb.GTL", "my pcb.G1", "my pcb.G2", "my pcb.GBL", "my pcb.GM",
                        "my pcb-RoundHoles.TXT"),
                at(0, 0, "my pcb_Copper_Signal_Top.gbr", "my pcb_Copper_Signal_1.gbr",
                        "my pcb_Copper_Signal_2.gbr", "my pcb_Copper_Signal_Bot.gbr", "my pcb_Profile.gbr"));

        assertEquals(2, spec.getSetCount());
        assertEquals(4, spec.getCopperLayerCount());
        assertTrue(spec.hasDrill());
        assertFalse(superseded(spec).contains("my pcb-RoundHoles.TXT"));
    }

    @Test
    @DisplayName("Copper exported twice under two naming schemes beside one set of everything else")
    void onlyTheCopperTwice() {
        List<String> names = List.of(
                "unit_Copper_1_Top.gbr", "unit_Copper_2.gbr", "unit_Copper_3.gbr", "unit_Copper_4_Bot.gbr",
                "unit_Copper_Signal_1.gbr", "unit_Copper_Signal_2.gbr", "unit_Copper_Signal_Bot.gbr",
                "unit_Copper_Signal_Top.gbr", "unit_Profile.gbr", "unit_Soldermask_Top.gbr");
        DuplicateSets sets = DuplicateSets.detect(names, List.of(
                copper(LayerSide.TOP, null), copper(LayerSide.INNER, 1), copper(LayerSide.INNER, 2),
                copper(LayerSide.BOTTOM, null),
                copper(LayerSide.INNER, 1), copper(LayerSide.INNER, 2), copper(LayerSide.BOTTOM, null),
                copper(LayerSide.TOP, null),
                new LayerClassification("profile", LayerFunction.OUTLINE, LayerSide.NA),
                new LayerClassification("mask", LayerFunction.SOLDERMASK, LayerSide.TOP)));

        assertEquals(2, sets.count());
        // Each scheme keeps its own four layers, and the files both sets share belong to neither.
        for (int i = 0; i < 4; i++) {
            assertEquals(0, sets.setOf(i), names.get(i));
            assertEquals(1, sets.setOf(i + 4), names.get(i + 4));
            assertFalse(sets.isSuperseded(i));
            assertTrue(sets.isSuperseded(i + 4));
        }
        assertEquals(DuplicateSets.SHARED, sets.setOf(8));
        assertEquals(DuplicateSets.SHARED, sets.setOf(9));
    }

    @Test
    @DisplayName("A specification re-derived from stored layers finds the same sets")
    void survivesRederivation() {
        BoardSpecification spec = analyze(
                at(160, 90, "Gerber/board.GTL", "Gerber/board.GBL", "Gerber/board.GM"),
                at(-15, -10, "GerberX2/board_Copper_Signal_Top.gbr", "GerberX2/board_Copper_Signal_Bot.gbr",
                        "GerberX2/board_Profile.gbr", "GerberX2/board_Legend_Top.gbr"));
        BoardSpecification again = BoardSpecification.from(spec.getLayers());

        assertEquals(2, again.getCopperLayerCount());
        assertEquals(30.0, again.getSizeXMm(), 1e-6);
        assertEquals(superseded(spec), superseded(again));
    }

    @Test
    @DisplayName("The only outline of an upload stays in play even when the other set exported it")
    void theOnlyOutlineIsKept() {
        BoardSpecification spec = analyze(
                at(0, 0, "Gerber/board.GTL", "Gerber/board.GBL", "Gerber/board.GM"),
                at(0, 0, "GerberX2/board_Copper_Signal_Top.gbr", "GerberX2/board_Copper_Signal_Bot.gbr",
                        "GerberX2/board_Soldermask_Top.gbr", "GerberX2/board_Legend_Top.gbr"));

        assertEquals(2, spec.getCopperLayerCount());
        assertTrue(spec.hasOutline());
        assertEquals(List.of("Gerber/board.GTL", "Gerber/board.GBL"), superseded(spec));
    }

    @Test
    @DisplayName("An ordinary four-layer set is one set")
    void ordinarySet() {
        BoardSpecification spec = analyze(
                at(0, 0, "board.GTL", "board.G1", "board.G2", "board.GBL", "board.GM"), List.of());

        assertEquals(1, spec.getSetCount());
        assertFalse(spec.hasDuplicateSets());
        assertEquals(4, spec.getCopperLayerCount());
        assertTrue(spec.getSupersededLayers().isEmpty());
    }

    @Test
    @DisplayName("A signal layer and a plane both read as inner 1 are two layers of one board")
    void repeatedInnerPositionAlone() {
        DuplicateSets sets = DuplicateSets.detect(
                List.of("board.GTL", "board.G1", "board.GP1", "board.GBL"),
                List.of(copper(LayerSide.TOP, null), copper(LayerSide.INNER, 1),
                        copper(LayerSide.INNER, 1), copper(LayerSide.BOTTOM, null)));

        assertFalse(sets.found());
    }

    @Test
    @DisplayName("A two-layer and a four-layer board in one upload count as the larger")
    void twoDifferentBoards() {
        DuplicateSets sets = DuplicateSets.detect(
                List.of("a/main.GTL", "a/main.G1", "a/main.G2", "a/main.GBL", "b/adapter.GTL", "b/adapter.GBL"),
                List.of(copper(LayerSide.TOP, null), copper(LayerSide.INNER, 1), copper(LayerSide.INNER, 2),
                        copper(LayerSide.BOTTOM, null), copper(LayerSide.TOP, null), copper(LayerSide.BOTTOM, null)));

        assertEquals(2, sets.count());
        assertEquals(0, sets.primary());
        assertTrue(sets.isSuperseded(4));
        assertTrue(sets.isSuperseded(5));
        assertFalse(sets.isSuperseded(1));
    }

    @Test
    @DisplayName("Two top copper files against one bottom is a misreading, not a second set")
    void unevenOuterLayers() {
        DuplicateSets sets = DuplicateSets.detect(
                List.of("board - Top Copper.gbr", "board - Inner Top plane.gbr", "board - Bottom Copper.gbr"),
                List.of(copper(LayerSide.TOP, null), copper(LayerSide.TOP, null), copper(LayerSide.BOTTOM, null)));

        assertFalse(sets.found());
    }

    @Test
    @DisplayName("Two files that both state layer 1 are one layer twice, even beside a single bottom")
    void statedPositionSettlesUnevenOuterLayers() {
        DuplicateSets sets = DuplicateSets.detect(
                List.of("board.GTL", "board_Copper_Signal_Top.gbr", "board.GBL"),
                List.of(copper(LayerSide.TOP, null), copper(LayerSide.TOP, null), copper(LayerSide.BOTTOM, null)),
                java.util.Arrays.asList(1, 1, 2));

        assertEquals(2, sets.count());
        assertEquals(0, sets.primary());
        assertFalse(sets.isSuperseded(0));
        assertTrue(sets.isSuperseded(1));
        assertFalse(sets.isSuperseded(2));
    }

    @Test
    @DisplayName("An inner layer stated as layer 2 twice is one layer, exported twice")
    void statedPositionSettlesARepeatedInnerLayer() {
        DuplicateSets sets = DuplicateSets.detect(
                List.of("board.GTL", "board.G1", "board_Copper_Signal_1.gbr", "board.GBL"),
                List.of(copper(LayerSide.TOP, null), copper(LayerSide.INNER, 1),
                        copper(LayerSide.INNER, 1), copper(LayerSide.BOTTOM, null)),
                java.util.Arrays.asList(1, 2, 2, 3));

        assertEquals(2, sets.count());
        long copies = java.util.stream.IntStream.range(0, 4).filter(sets::isSuperseded).count();
        assertEquals(1, copies);
        assertTrue(sets.isSuperseded(1) || sets.isSuperseded(2));
    }

    @Test
    @DisplayName("A repeated inner number is left alone when only one of the files states it")
    void aNumberFromTheNameIsNotAStatedPosition() {
        DuplicateSets sets = DuplicateSets.detect(
                List.of("board.GTL", "board.G1", "board.GP1", "board.GBL"),
                List.of(copper(LayerSide.TOP, null), copper(LayerSide.INNER, 1),
                        copper(LayerSide.INNER, 1), copper(LayerSide.BOTTOM, null)),
                java.util.Arrays.asList(1, 2, null, 4));

        assertFalse(sets.found());
    }

    @Test
    @DisplayName("The stated position is read from X2 and from Altium's header, never from the name")
    void parsesTheStatedPosition() {
        assertEquals(4, com.deltaproto.deltagerber.classify.LayerClassifier.parseStackPosition(
                "%TF.FileFunction,Copper,L4,Bot,Signal*%\n"));
        assertEquals(3, com.deltaproto.deltagerber.classify.LayerClassifier.parseStackPosition(
                "G04 Layer_Physical_Order=3*\n"));
        assertEquals(null, com.deltaproto.deltagerber.classify.LayerClassifier.parseStackPosition(
                "%TF.FileFunction,Soldermask,Top*%\n%FSLAX24Y24*%\n"));
    }

    private static LayerClassification copper(LayerSide side, Integer number) {
        return new LayerClassification("copper", LayerFunction.COPPER, side, number);
    }
}
