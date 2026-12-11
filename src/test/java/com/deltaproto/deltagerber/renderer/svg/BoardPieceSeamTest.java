package com.deltaproto.deltagerber.renderer.svg;

import com.deltaproto.deltagerber.model.gerber.GerberDocument;
import com.deltaproto.deltagerber.parser.GerberParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.awt.Shape;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * One board handed over as several subpaths meeting along seams is still one piece.
 *
 * <p>Java2D's {@code Area} does that to a resolved outline with large cut-outs, and
 * {@link BoardPieces} used to score each band on its own: on a 346 x 500 mm Altium backplane the
 * four bands beside the central window held few pads next to the connector fields above and
 * below, were dropped as "tables", and the realistic view lost a strip of board from edge to edge.
 * The synthetic cases state the seamed path directly — which bands {@code Area} produces is its
 * own business — and the real set, a customer design, runs when it is present under the
 * gitignored {@code excluded/} directory.
 */
class BoardPieceSeamTest {

    /**
     * A 40 x 90 board with a 10 x 30 window in the middle, cut the way {@code Area} cuts it: a
     * bottom band, the two strips beside the window, and a top band.
     */
    private static final String BANDED_BOARD =
            "M 0 0 L 40 0 L 40 30 L 0 30 Z"
            + " M 0 30 L 15 30 L 15 60 L 0 60 Z"
            + " M 25 30 L 40 30 L 40 60 L 25 60 Z"
            + " M 0 60 L 40 60 L 40 90 L 0 90 Z";

    /** A frame drawn clear of the board, as a stack-up table is. */
    private static final String TABLE = " M 0 -20 L 40 -20 L 40 -10 L 0 -10 Z";

    /** Pads crowded into the top and bottom bands, one in each strip beside the window. */
    private static List<double[]> connectorFields() {
        List<double[]> flashes = new ArrayList<>();
        for (double x = 2; x < 40; x += 2) {
            for (double y = 2; y < 30; y += 2) {
                flashes.add(new double[]{x, y});
                flashes.add(new double[]{x, y + 60});
            }
        }
        flashes.add(new double[]{7, 45});
        flashes.add(new double[]{33, 45});
        return flashes;
    }

    @Test
    void bandsMeetingAlongSeamsAreOnePiece() {
        BoardOutline outline = BoardPieces.select(new BoardOutline(BANDED_BOARD, true), connectorFields());

        assertEquals(1, outline.getIslandCount());
        assertEquals(1, outline.getPieceCount());
        assertFalse(outline.droppedPieces());
        assertEquals(BANDED_BOARD, outline.getSvgPath(), "nothing dropped, so the path is untouched");
    }

    @Test
    void aTableBesideABandedBoardIsStillDropped() {
        BoardOutline outline = BoardPieces.select(
                new BoardOutline(BANDED_BOARD + TABLE, true), connectorFields());

        assertEquals(2, outline.getIslandCount());
        assertEquals(1, outline.getPieceCount());
        assertTrue(outline.droppedPieces());
        Shape shape = outline.toShape();
        assertTrue(shape.contains(7, 45), "the strip beside the window is board");
        assertTrue(shape.contains(33, 45));
        assertFalse(shape.contains(20, 45), "the window stays open");
        assertFalse(shape.contains(20, -15), "the table is not board");
    }

    @Test
    void piecesTouchingAtACornerShareNoSeam() {
        // Two squares meeting at (10, 10) only: nothing joins them, so the empty one is dropped.
        String corner = "M 0 0 L 10 0 L 10 10 L 0 10 Z M 10 10 L 20 10 L 20 20 L 10 20 Z";
        List<double[]> flashes = new ArrayList<>();
        for (double x = 1; x < 10; x++) flashes.add(new double[]{x, 5});

        BoardOutline outline = BoardPieces.select(new BoardOutline(corner, true), flashes);

        assertEquals(2, outline.getIslandCount());
        assertEquals(1, outline.getPieceCount());
        assertFalse(outline.toShape().contains(15, 15));
    }

    // ---- the real set ----------------------------------------------------------------------

    private static final Path FIXTURE = Paths.get("excluded/backplane-v19/Gerber");
    private static final String NAME = "2026-12-11 PCBA - Backplane V1.9 Gerber.";

    static boolean fixtureIsPresent() {
        return Files.isRegularFile(FIXTURE.resolve(NAME + "GM"));
    }

    private static MultiLayerSVGRenderer.Layer layer(String ext, LayerType type) throws IOException {
        GerberDocument doc = new GerberParser().parse(Files.readString(FIXTURE.resolve(NAME + ext)));
        return new MultiLayerSVGRenderer.Layer(NAME + ext, doc).setLayerType(type);
    }

    @Test
    @EnabledIf("fixtureIsPresent")
    void backplaneResolvesTheSameWithCopperAsWithout() throws IOException {
        MultiLayerSVGRenderer.Layer profile = layer("GM", LayerType.OUTLINE);
        List<MultiLayerSVGRenderer.Layer> set = new ArrayList<>(List.of(profile,
                layer("GTL", LayerType.COPPER_TOP), layer("GBL", LayerType.COPPER_BOTTOM)));
        for (String inner : List.of("G1", "G2", "G3", "G4")) {
            set.add(layer(inner, LayerType.COPPER_INNER));
        }
        MultiLayerSVGRenderer renderer = new MultiLayerSVGRenderer();

        BoardOutline alone = renderer.resolveBoardOutline(List.of(profile));
        BoardOutline withCopper = renderer.resolveBoardOutline(set);

        assertEquals(alone.getSvgPath(), withCopper.getSvgPath());
        assertEquals(1, withCopper.getIslandCount());
        assertEquals(1, withCopper.getPieceCount());
        assertFalse(withCopper.droppedPieces());

        Shape board = withCopper.toShape();
        Rectangle2D box = board.getBounds2D();
        assertEquals(346.0, box.getWidth(), 0.01);
        assertEquals(500.0, box.getHeight(), 0.01);
        // The band that went missing — 108.8 to 257 mm up the board, either side of the window —
        // is board again, and the window is not.
        assertTrue(board.contains(60, 130), "left of the window");
        assertTrue(board.contains(300, 240), "right of the window");
        assertFalse(board.contains(165, 165), "the 94 x 186 mm window");
    }
}
