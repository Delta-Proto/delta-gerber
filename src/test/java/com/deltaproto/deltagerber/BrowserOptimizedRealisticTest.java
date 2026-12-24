package com.deltaproto.deltagerber;

import com.deltaproto.deltagerber.model.gerber.GerberDocument;
import com.deltaproto.deltagerber.parser.ExcellonParser;
import com.deltaproto.deltagerber.parser.GerberParser;
import com.deltaproto.deltagerber.renderer.svg.LayerType;
import com.deltaproto.deltagerber.renderer.svg.MultiLayerSVGRenderer;
import com.deltaproto.deltagerber.renderer.svg.MultiLayerSVGRenderer.Layer;
import com.deltaproto.deltagerber.renderer.svg.MultiLayerSVGRenderer.Side;
import com.deltaproto.deltagerber.renderer.svg.SoldermaskColor;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link MultiLayerSVGRenderer#setBrowserOptimized} changes how the realistic view is written,
 * never what it shows: merged paths and geometric clips in place of one element per object
 * under three luminance masks. The picture is pinned by rasterising both outputs and comparing
 * them, on a synthetic board that holds every construct the optimised writer treats specially
 * and on the Arduino Uno.
 */
public class BrowserOptimizedRealisticTest {

    private static int u(double mm) { return (int) Math.round(mm * 10000); } // FSLAX44 MM

    private static String xy(double x, double y) { return "X" + u(x) + "Y" + u(y); }

    private static final String HEADER = "G04 synthetic*\n%FSLAX44Y44*%\n%MOMM*%\nG01*\n"
        + "%ADD10C,1.6000*%\n%ADD11R,2.4000X1.2000*%\n%ADD12O,2.6000X1.0000*%\n%ADD13C,0.3000*%\n"
        + "%ADD14P,2.0000X6X15.0*%\n%ADD15C,2.4000*%\n%ADD16R,3.0000X1.8000*%\n%ADD17C,0.1500*%\n"
        + "%ADD18C,2.2000X0.8000*%\n";

    private static String rect(double x0, double y0, double x1, double y1, boolean clockwise) {
        String a = xy(x1, y0), b = xy(x0, y1);
        return "G36*\n" + xy(x0, y0) + "D02*\n" + (clockwise ? b : a) + "D01*\n" + xy(x1, y1) + "D01*\n"
            + (clockwise ? a : b) + "D01*\n" + xy(x0, y0) + "D01*\nG37*\n";
    }

    private static GerberDocument gerber(String body) {
        return new GerberParser().parse(HEADER + body + "M02*\n");
    }

    /**
     * A 40 × 30 board: round, rectangular, obround, polygon and rotated/mirrored pads, a pad with
     * a hole in it, traces, an arc, a region drawn clockwise overlapping one drawn the other way,
     * a clear object in the copper, the mask and the legend, a hole on the board edge, two holes
     * that overlap and a slot.
     */
    private static List<Layer> board() {
        List<Layer> layers = new ArrayList<>();
        layers.add(new Layer("outline", gerber(rect(0, 0, 40, 30, false))).setLayerType(LayerType.OUTLINE));

        String pads = "D10*\n" + xy(5, 5) + "D03*\n" + xy(10, 5) + "D03*\n"
            + "D11*\n" + xy(16, 5) + "D03*\n"
            + "D12*\n" + xy(22, 5) + "D03*\n"
            + "D14*\n" + xy(28, 5) + "D03*\n"
            + "D18*\n" + xy(34, 5) + "D03*\n"
            + "%LR30.0*%\nD11*\n" + xy(16, 10) + "D03*\nD12*\n" + xy(22, 10) + "D03*\n"
            + "%LMX*%\nD14*\n" + xy(28, 10) + "D03*\n%LMN*%\n%LR0.0*%\n";
        String copper = pads
            + "D13*\n" + xy(5, 5) + "D02*\n" + xy(5, 14) + "D01*\n" + xy(12, 20) + "D01*\n" + xy(30, 20) + "D01*\n"
            + "G75*\nG03*\n" + xy(34, 16) + "I0J-40000D01*\nG01*\n"
            + rect(4, 22, 20, 28, true) + rect(16, 24, 36, 29, false)
            + "%LPC*%\nD10*\n" + xy(18, 26) + "D03*\n" + "D13*\n" + xy(6, 23) + "D02*\n" + xy(12, 27) + "D01*\n"
            + "%LPD*%\nD13*\n" + xy(18, 26) + "D03*\n";
        layers.add(new Layer("copper", gerber(copper)).setLayerType(LayerType.COPPER_TOP));

        String mask = "D15*\n" + xy(5, 5) + "D03*\n" + xy(10, 5) + "D03*\n" + xy(28, 5) + "D03*\n" + xy(34, 5) + "D03*\n"
            + xy(28, 10) + "D03*\n"
            + "D16*\n" + xy(16, 5) + "D03*\n" + xy(22, 5) + "D03*\n" + xy(16, 10) + "D03*\n" + xy(22, 10) + "D03*\n"
            + "D13*\n" + xy(8, 25) + "D02*\n" + xy(30, 26.5) + "D01*\n"
            + rect(24, 18, 32, 22, true)
            + "%LPC*%\n" + rect(26, 19, 28, 21, false) + "%LPD*%\n";
        layers.add(new Layer("mask", gerber(mask)).setLayerType(LayerType.SOLDERMASK_TOP));

        String legend = "D17*\n" + xy(2, 2) + "D02*\n" + xy(38, 2) + "D01*\n" + xy(38, 12) + "D01*\n" + xy(2, 12) + "D01*\n"
            + xy(2, 2) + "D01*\n" + rect(3, 15, 11, 18, false)
            + "%LPC*%\nD17*\n" + xy(4, 16.5) + "D02*\n" + xy(10, 16.5) + "D01*\n%LPD*%\n";
        layers.add(new Layer("legend", gerber(legend)).setLayerType(LayerType.SILKSCREEN_TOP));

        layers.add(new Layer("paste", gerber("D11*\n" + xy(16, 5) + "D03*\n" + xy(22, 5) + "D03*\n"))
            .setLayerType(LayerType.PASTE_TOP));

        String drill = "M48\nMETRIC,TZ\nT1C0.8\nT2C1.2\nT3C1.0\n%\nT1\nX5.0Y5.0\nX10.0Y5.0\nX34.0Y5.0\n"
            + "T2\nX40.0Y15.0\nX20.0Y15.0\nX20.8Y15.0\nT3\nX30.0Y12.0G85X34.0Y12.0\nM30\n";
        layers.add(new Layer("drill", new ExcellonParser().parse(drill)).setLayerType(LayerType.DRILL_PLATED));
        return layers;
    }

    /** Rasterised at the viewBox's own aspect — given a width alone, Batik letterboxes into 400 px. */
    private static BufferedImage raster(String svg, int widthPx) throws Exception {
        Matcher vb = Pattern.compile("viewBox=\"\\S+ \\S+ (\\S+) (\\S+)\"").matcher(svg);
        assertTrue(vb.find(), "viewBox");
        int heightPx = (int) Math.round(widthPx * Double.parseDouble(vb.group(2)) / Double.parseDouble(vb.group(1)));
        return ImageIO.read(new ByteArrayInputStream(
            MultiLayerSVGRenderer.rasterizeSvgToPng(svg, widthPx, heightPx)));
    }

    private static final int BLOCK = 4;

    /**
     * How much of the board differs, as a fraction of its area. Compared in blocks of 4 × 4
     * pixels, averaged: the two outputs antialias an edge differently (a merged path covers a
     * pixel once where overlapping elements each add their coverage, and a clip path is not a
     * mask), and that is noise here. A missing layer, a wrong colour or a hole that did not
     * punch through changes whole blocks.
     */
    private static double difference(BufferedImage a, BufferedImage b) {
        assertEquals(a.getWidth(), b.getWidth());
        assertEquals(a.getHeight(), b.getHeight());
        long differing = 0, board = 0;
        for (int y = 0; y + BLOCK <= a.getHeight(); y += BLOCK) {
            for (int x = 0; x + BLOCK <= a.getWidth(); x += BLOCK) {
                int[] p = average(a, x, y), q = average(b, x, y);
                if (p[3] == 0 && q[3] == 0) continue;
                board++;
                int d = 0;
                for (int c = 0; c < 4; c++) d = Math.max(d, Math.abs(p[c] - q[c]));
                if (d > 48) differing++;
            }
        }
        assertTrue(board > 100, "there is a board to compare");
        return differing / (double) board;
    }

    /** Premultiplied mean colour of one block, and its mean alpha. */
    private static int[] average(BufferedImage img, int x0, int y0) {
        int[] sum = new int[4];
        for (int y = y0; y < y0 + BLOCK; y++) {
            for (int x = x0; x < x0 + BLOCK; x++) {
                int p = img.getRGB(x, y), alpha = p >>> 24;
                sum[0] += (p >> 16 & 255) * alpha / 255;
                sum[1] += (p >> 8 & 255) * alpha / 255;
                sum[2] += (p & 255) * alpha / 255;
                sum[3] += alpha;
            }
        }
        for (int c = 0; c < 4; c++) sum[c] /= BLOCK * BLOCK;
        return sum;
    }

    /** The same document looking only at {@code box} (Gerber frame), through the viewport's Y flip. */
    private static String frame(String svg, com.deltaproto.deltagerber.model.gerber.BoundingBox box) {
        Matcher flip = Pattern.compile("<g id=\"viewport\" transform=\"translate\\(0, (-?[0-9.]+)\\)").matcher(svg);
        assertTrue(flip.find(), "viewport flip");
        double top = Double.parseDouble(flip.group(1)) - box.getMaxY();
        return svg.replaceFirst("viewBox=\"[^\"]*\"", String.format(java.util.Locale.US,
            "viewBox=\"%f %f %f %f\"", box.getMinX() - 1, top - 1, box.getWidth() + 2, box.getHeight() + 2));
    }

    private static int count(String svg, String needle) {
        int n = 0;
        for (int i = svg.indexOf(needle); i >= 0; i = svg.indexOf(needle, i + 1)) n++;
        return n;
    }

    @Test
    void syntheticBoardRendersTheSamePicture() throws Exception {
        String plain = new MultiLayerSVGRenderer().renderRealisticSide(board(), Side.TOP);
        String optimized = new MultiLayerSVGRenderer().setBrowserOptimized(true).renderRealisticSide(board(), Side.TOP);
        assertNotEquals(plain, optimized, "the optimised structure was used, not the fallback");

        double diff = difference(raster(plain, 2400), raster(optimized, 2400));
        System.out.printf("synthetic: %.3f%% of the board differs%n", diff * 100);
        assertTrue(diff < 0.003, "optimised output differs from the default on " + diff * 100 + "% of pixels");
    }

    @Test
    void theBoardIsNotBlank() throws Exception {
        // The comparison above would pass on two empty images.
        BufferedImage img = raster(new MultiLayerSVGRenderer().setBrowserOptimized(true)
            .renderRealisticSide(board(), Side.TOP), 800);
        java.util.Set<Integer> colours = new java.util.HashSet<>();
        for (int y = 0; y < img.getHeight(); y += 2) {
            for (int x = 0; x < img.getWidth(); x += 2) colours.add(img.getRGB(x, y));
        }
        assertTrue(colours.size() > 20, "laminate, copper, finish, mask, legend and their edges");
    }

    @Test
    void noLuminanceMasksAndAFewElements() {
        String plain = new MultiLayerSVGRenderer().renderRealisticSide(board(), Side.TOP);
        String optimized = new MultiLayerSVGRenderer().setBrowserOptimized(true).renderRealisticSide(board(), Side.TOP);

        assertFalse(optimized.contains("mech-mask"), "drill holes are in the board clip, not a mask");
        assertFalse(optimized.contains("sm-top-mask"), "the soldermask is painted over, not cut out");
        assertFalse(optimized.contains("cf-top-mask"), "the finish is clipped to the openings, not masked");
        assertEquals(0, count(optimized, "<mask "), "clears are geometry, and so are the stencil's apertures");
        assertTrue(Pattern.compile("<g class=\"pcb-stencil\" display=\"none\">\\s*<path fill=\"#[0-9a-f]{6}\" d=\"M[^\"]+\"/>\\s*</g>")
            .matcher(optimized).find(), "the stencil is one path: the foil with the apertures cut out");
        assertTrue(optimized.contains("<clipPath id=\"board-outline\">"));
        assertTrue(optimized.contains("<clipPath id=\"sm-top-open\">"));
        assertEquals(0, count(optimized, "<line "), "no per-object strokes");
        assertEquals(0, count(optimized, "<circle "));
        assertTrue(count(optimized, "<") < count(plain, "<"), "fewer elements than the default output");
    }

    @Test
    void viewerHooksSurvive() {
        String svg = new MultiLayerSVGRenderer().setBrowserOptimized(true)
            .setSoldermaskColor(SoldermaskColor.BLUE).renderRealisticSide(board(), Side.TOP);
        assertTrue(svg.contains("<g id=\"viewport\""));
        assertEquals(1, count(svg, "class=\"pcb-soldermask\""), "one rect to recolour");
        assertTrue(Pattern.compile("<rect class=\"pcb-soldermask\"[^>]* fill=\""
            + Pattern.quote(SoldermaskColor.BLUE.getMaskColor()) + "\"").matcher(svg).find());
        assertEquals(1, count(svg, "class=\"pcb-silkscreen\""));
        assertTrue(svg.contains("<g class=\"pcb-paste\" display=\"none\""));
        assertTrue(svg.contains("<g class=\"pcb-stencil\" display=\"none\""));
    }

    @Test
    void boardWithoutSoldermaskFinishKeepsItsLegendOffTheOpenings() throws Exception {
        MultiLayerSVGRenderer plain = new MultiLayerSVGRenderer().setSoldermaskColor(SoldermaskColor.NONE);
        MultiLayerSVGRenderer optimized = new MultiLayerSVGRenderer().setSoldermaskColor(SoldermaskColor.NONE)
            .setBrowserOptimized(true);
        String svg = optimized.renderRealisticSide(board(), Side.TOP);
        assertFalse(svg.contains("pcb-soldermask"), "no mask sheet");
        double diff = difference(raster(plain.renderRealisticSide(board(), Side.TOP), 2400), raster(svg, 2400));
        assertTrue(diff < 0.003, "differs on " + diff * 100 + "% of pixels");
    }

    @Test
    void idPrefixReachesEveryIdAndReference() {
        String svg = new MultiLayerSVGRenderer().setBrowserOptimized(true).setIdPrefix("b1-")
            .renderRealisticSide(board(), Side.TOP);
        Matcher ids = Pattern.compile(" id=\"([^\"]+)\"").matcher(svg);
        while (ids.find()) assertTrue(ids.group(1).startsWith("b1-"), ids.group(1));
        Matcher refs = Pattern.compile("url\\(#([^)]+)\\)|href=\"#([^\"]+)\"").matcher(svg);
        int n = 0;
        while (refs.find()) {
            String ref = refs.group(1) != null ? refs.group(1) : refs.group(2);
            assertTrue(ref.startsWith("b1-"), ref);
            assertTrue(svg.contains(" id=\"" + ref + "\""), "dangling reference " + ref);
            n++;
        }
        assertTrue(n >= 3, "board clip, openings clip and the paste references");
    }

    @Test
    void whatItCannotExpressFallsBackToTheDefaultOutput() {
        List<Layer> layers = board();
        assertEquals(new MultiLayerSVGRenderer().setFlipY(false).renderRealisticSide(layers, Side.TOP),
            new MultiLayerSVGRenderer().setFlipY(false).setBrowserOptimized(true).renderRealisticSide(layers, Side.TOP));
    }

    @Test
    void pngIsRasterisedFromTheDefaultOutputEitherWay() {
        byte[] plain = new MultiLayerSVGRenderer().renderRealisticSidePng(board(), Side.TOP, 400);
        byte[] optimized = new MultiLayerSVGRenderer().setBrowserOptimized(true)
            .renderRealisticSidePng(board(), Side.TOP, 400);
        assertArrayEquals(plain, optimized);
    }

    @Test
    void arduinoUnoRendersTheSamePictureBothSides() throws Exception {
        Path dir = Path.of("testdata/arduino-uno");
        if (!Files.exists(dir.resolve("arduino-uno.cmp"))) {
            System.out.println("arduino-uno test data not found, skipping");
            return;
        }
        GerberParser parser = new GerberParser();
        List<Layer> layers = new ArrayList<>();
        String[][] files = {{"gko", "OUTLINE"}, {"cmp", "COPPER_TOP"}, {"sol", "COPPER_BOTTOM"},
            {"stc", "SOLDERMASK_TOP"}, {"sts", "SOLDERMASK_BOTTOM"}, {"plc", "SILKSCREEN_TOP"}};
        for (String[] f : files) {
            layers.add(new Layer(f[0], parser.parse(Files.readString(dir.resolve("arduino-uno." + f[0]))))
                .setLayerType(LayerType.valueOf(f[1])));
        }
        layers.add(new Layer("drd", new ExcellonParser().parse(Files.readString(dir.resolve("arduino-uno.drd"))))
            .setLayerType(LayerType.DRILL));
        layers = MultiLayerSVGRenderer.alignDrillLayers(layers);

        com.deltaproto.deltagerber.model.gerber.BoundingBox edge = layers.get(0).getBoundingBox();
        for (Side side : Side.values()) {
            // Framed to the board: the set's own extent is five times as wide (a drill legend),
            // and at that scale EAGLE's 0.1 mm brush strokes are under a pixel in the default
            // output — which then shows a painted pad paler than it is.
            String plain = frame(new MultiLayerSVGRenderer().renderRealisticSide(layers, side), edge);
            String optimized = frame(new MultiLayerSVGRenderer().setBrowserOptimized(true)
                .renderRealisticSide(layers, side), edge);
            assertTrue(count(optimized, "<") * 20 < count(plain, "<"),
                side + ": " + count(optimized, "<") + " elements against " + count(plain, "<"));
            assertTrue(optimized.length() * 3 < plain.length(), side + ": a third of the bytes at most");
            BufferedImage plainImage = raster(plain, 2400), optimizedImage = raster(optimized, 2400);
            Path out = Files.createDirectories(Path.of("target/browser-optimized"));
            ImageIO.write(plainImage, "png", out.resolve("arduino-" + side + "-default.png").toFile());
            ImageIO.write(optimizedImage, "png", out.resolve("arduino-" + side + "-optimized.png").toFile());
            double diff = difference(plainImage, optimizedImage);
            System.out.printf("arduino %s: %.3f%% of the board differs%n", side, diff * 100);
            assertTrue(diff < 0.005, side + " differs on " + diff * 100 + "% of pixels");
        }
    }
}
