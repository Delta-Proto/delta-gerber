package com.deltaproto.deltagerber;

import com.deltaproto.deltagerber.parser.ExcellonParser;
import com.deltaproto.deltagerber.parser.GerberParser;
import com.deltaproto.deltagerber.renderer.svg.LayerType;
import com.deltaproto.deltagerber.renderer.svg.MultiLayerSVGRenderer;
import com.deltaproto.deltagerber.renderer.svg.MultiLayerSVGRenderer.Layer;
import com.deltaproto.deltagerber.renderer.svg.MultiLayerSVGRenderer.Side;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for {@link MultiLayerSVGRenderer#renderBoardOverviewPng}: realistic board
 * composited over an all-layers underlay so annotation content drawn outside the
 * board outline (drill charts, fab notes) stays visible in a single image.
 */
class BoardOverviewRenderTest {

    private static Layer gerber(String file, LayerType type) throws Exception {
        String content = Files.readString(Path.of("testdata/arduino-uno/" + file));
        Layer l = new Layer(file, new GerberParser().parse(content));
        l.setLayerType(type);
        return l;
    }

    private static List<Layer> arduinoLayers() throws Exception {
        List<Layer> layers = new ArrayList<>();
        layers.add(gerber("arduino-uno.gko", LayerType.OUTLINE));
        layers.add(gerber("arduino-uno.cmp", LayerType.COPPER_TOP));
        layers.add(gerber("arduino-uno.sol", LayerType.COPPER_BOTTOM));
        layers.add(gerber("arduino-uno.stc", LayerType.SOLDERMASK_TOP));
        layers.add(gerber("arduino-uno.sts", LayerType.SOLDERMASK_BOTTOM));
        layers.add(gerber("arduino-uno.plc", LayerType.SILKSCREEN_TOP));
        Layer drill = new Layer("arduino-uno.drd",
                new ExcellonParser().parse(Files.readString(Path.of("testdata/arduino-uno/arduino-uno.drd"))));
        drill.setLayerType(LayerType.DRILL);
        layers.add(drill);
        return layers;
    }

    @Test
    void overviewRendersAtRequestedWidthWithWhiteBackground() throws Exception {
        byte[] png = new MultiLayerSVGRenderer()
                .renderBoardOverviewPng(arduinoLayers(), Side.TOP, 1200);
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(img);
        assertEquals(1200, img.getWidth());
        assertTrue(img.getHeight() > 0);
        // white background in the corner (canvas is opaque RGB)
        assertEquals(0xFFFFFF, img.getRGB(0, 0) & 0xFFFFFF);
        // board content somewhere in the middle — not all white
        boolean nonWhite = false;
        for (int x = 0; x < img.getWidth() && !nonWhite; x += 20) {
            for (int y = 0; y < img.getHeight() && !nonWhite; y += 20) {
                if ((img.getRGB(x, y) & 0xFFFFFF) != 0xFFFFFF) nonWhite = true;
            }
        }
        assertTrue(nonWhite, "overview should contain rendered content");
    }

    @Test
    void overviewWithoutOutlineDegradesToUnderlay() throws Exception {
        // Only a silkscreen layer — no outline, no copper to derive one from:
        // the realistic side fails, the overview must still return the underlay.
        List<Layer> layers = List.of(gerber("arduino-uno.plc", LayerType.SILKSCREEN_TOP));
        byte[] png = new MultiLayerSVGRenderer().renderBoardOverviewPng(layers, Side.TOP, 800);
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(img);
        assertEquals(800, img.getWidth());
    }

    /** A 20 x 20 mm board at the origin, with a note line 60..80 mm to its right on every layer. */
    private static Layer synthetic(String name, LayerType type, boolean negative, String body) {
        String header = "%FSLAX46Y46*%\n%MOMM*%\n"
                + (negative ? "G04 #@! TF.FilePolarity,Negative*\n" : "")
                + "%ADD10C,0.200000*%\n%ADD11C,2.000000*%\nG01*\n";
        String note = "D10*\nX60000000Y10000000D02*\nX80000000Y10000000D01*\n";
        Layer l = new Layer(name, new GerberParser().parse(header + body + note + "M02*\n"));
        l.setLayerType(type);
        return l;
    }

    @Test
    void negativePlaneDoesNotPaintTheSheetAroundTheBoard() throws Exception {
        // Altium plots the stack-up table on every layer when asked to, so a negative plane
        // layer's extent is the whole sheet. Inverted on its own it has no board to stop at
        // and fills that extent: a dark slab over the table the overview exists to show.
        String square = "D10*\nX0Y0D02*\nX20000000Y0D01*\nX20000000Y20000000D01*\nX0Y20000000D01*\nX0Y0D01*\n";
        String pads = "D11*\nX5000000Y5000000D03*\nX15000000Y15000000D03*\nX5000000Y15000000D03*\nX15000000Y5000000D03*\n";
        List<Layer> layers = List.of(
                synthetic("board.gko", LayerType.OUTLINE, false, square),
                synthetic("board.gtl", LayerType.COPPER_TOP, false, pads),
                synthetic("board.gp1", LayerType.COPPER_INNER, true, square + "D11*\nX10000000Y10000000D03*\n"),
                synthetic("board.gbl", LayerType.COPPER_BOTTOM, false, pads));

        BufferedImage img = ImageIO.read(new ByteArrayInputStream(
                new MultiLayerSVGRenderer().renderBoardOverviewPng(layers, Side.TOP, 1000)));
        double pxPerMm = img.getWidth() / 83.2;   // union 0..80 mm plus margins
        // Between the board (ends at 20 mm) and the note (starts at 60 mm), above the note line.
        int x = (int) Math.round(41.5 * pxPerMm);
        int y = (int) Math.round(img.getHeight() * 0.25);
        assertEquals(0xFFFFFF, img.getRGB(x, y) & 0xFFFFFF,
                "the sheet beside the board must stay white under a negative plane layer");
    }
}
