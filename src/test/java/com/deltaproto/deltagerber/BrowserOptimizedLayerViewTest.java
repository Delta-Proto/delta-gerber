package com.deltaproto.deltagerber;

import com.deltaproto.deltagerber.model.gerber.GerberDocument;
import com.deltaproto.deltagerber.parser.ExcellonParser;
import com.deltaproto.deltagerber.parser.GerberParser;
import com.deltaproto.deltagerber.renderer.svg.LayerType;
import com.deltaproto.deltagerber.renderer.svg.MultiLayerSVGRenderer;
import com.deltaproto.deltagerber.renderer.svg.MultiLayerSVGRenderer.Layer;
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
 * {@link MultiLayerSVGRenderer#setBrowserOptimized} on the layer view ({@code render}): the same
 * picture and the same {@code <g class="layer">} per layer for the viewer to show, hide and
 * recolour, holding a few merged paths instead of one element per Gerber object. A browser pays
 * per element, and a dense board zoomed at four frames a second.
 */
public class BrowserOptimizedLayerViewTest {

    private static int u(double mm) { return (int) Math.round(mm * 10000); } // FSLAX44 MM

    private static String xy(double x, double y) { return "X" + u(x) + "Y" + u(y); }

    private static final String HEADER = "G04 synthetic*\n%FSLAX44Y44*%\n%MOMM*%\nG01*\n"
        + "%ADD10C,1.6000*%\n%ADD11R,2.4000X1.2000*%\n%ADD12O,2.6000X1.0000*%\n%ADD13C,0.3000*%\n"
        + "%ADD14P,2.0000X6X15.0*%\n%ADD18C,2.2000X0.8000*%\n";

    private static String contour(double x0, double y0, double x1, double y1) {
        return xy(x0, y0) + "D02*\n" + xy(x1, y0) + "D01*\n" + xy(x1, y1) + "D01*\n" + xy(x0, y1) + "D01*\n"
            + xy(x0, y0) + "D01*\n";
    }

    private static GerberDocument gerber(String body) {
        return new GerberParser().parse(HEADER + body + "M02*\n");
    }

    /**
     * Two copper layers and a drill: every pad shape, rotated and mirrored flashes, traces, an arc,
     * a clear run over a pour, one region whose two contours overlap (even-odd between them: the
     * overlap is empty), overlapping holes and a slot.
     */
    private static List<Layer> layers() {
        List<Layer> layers = new ArrayList<>();
        String top = "D10*\n" + xy(5, 5) + "D03*\n" + "D11*\n" + xy(16, 5) + "D03*\n" + "D12*\n" + xy(22, 5) + "D03*\n"
            + "D14*\n" + xy(28, 5) + "D03*\n" + "D18*\n" + xy(34, 5) + "D03*\n"
            + "%LR30.0*%\nD11*\n" + xy(16, 10) + "D03*\n%LMX*%\nD14*\n" + xy(28, 10) + "D03*\n%LMN*%\n%LR0.0*%\n"
            + "D13*\n" + xy(5, 5) + "D02*\n" + xy(5, 14) + "D01*\n" + xy(12, 20) + "D01*\n" + xy(30, 20) + "D01*\n"
            + "G75*\nG03*\n" + xy(34, 16) + "I0J-40000D01*\nG01*\n"
            + "G36*\n" + contour(4, 22, 20, 28) + "G37*\n"
            + "%LPC*%\nD10*\n" + xy(8, 25) + "D03*\nD13*\n" + xy(12, 23) + "D02*\n" + xy(18, 27) + "D01*\n"
            + "%LPD*%\nD13*\n" + xy(8, 25) + "D03*\n";
        layers.add(new Layer("top copper", gerber(top)).setLayerType(LayerType.COPPER_TOP)
            .setColor("#c83434").setOpacity(0.85));

        String bottom = "G36*\n" + contour(22, 21, 32, 29) + contour(28, 23, 38, 27) + "G37*\n"
            + "D13*\n" + xy(2, 2) + "D02*\n" + xy(38, 2) + "D01*\n" + xy(38, 18) + "D01*\n";
        layers.add(new Layer("bottom copper", gerber(bottom)).setLayerType(LayerType.COPPER_BOTTOM)
            .setColor("#4d7fc4").setOpacity(0.85));

        String drill = "M48\nMETRIC,TZ\nT1C0.8\nT2C1.2\nT3C1.0\n%\nT1\nX5.0Y5.0\nX34.0Y5.0\n"
            + "T2\nX20.0Y15.0\nX20.8Y15.0\nT3\nX30.0Y12.0G85X34.0Y12.0\nM30\n";
        layers.add(new Layer("drill", new ExcellonParser().parse(drill)).setLayerType(LayerType.DRILL_PLATED)
            .setColor("#f2f2f2").setOpacity(0.85));
        return layers;
    }

    private static List<Layer> arduino() throws Exception {
        List<Layer> layers = new ArrayList<>();
        String[][] files = {{"arduino-uno.cmp", "#c83434"}, {"arduino-uno.sol", "#4d7fc4"},
            {"arduino-uno.stc", "#d864ff"}, {"arduino-uno.plc", "#f2eda1"}, {"arduino-uno.gko", "#d0d2cd"}};
        for (String[] f : files) {
            layers.add(new Layer(f[0], new GerberParser().parse(Files.readString(Path.of("testdata/arduino-uno", f[0]))))
                .setColor(f[1]).setOpacity(0.85));
        }
        layers.add(new Layer("arduino-uno.drd",
            new ExcellonParser().parse(Files.readString(Path.of("testdata/arduino-uno/arduino-uno.drd"))))
            .setColor("#f2f2f2").setOpacity(0.85));
        return layers;
    }

    private static BufferedImage raster(String svg, int widthPx) throws Exception {
        Matcher vb = Pattern.compile("viewBox=\"\\S+ \\S+ (\\S+) (\\S+)\"").matcher(svg);
        assertTrue(vb.find(), "viewBox");
        int heightPx = (int) Math.round(widthPx * Double.parseDouble(vb.group(2)) / Double.parseDouble(vb.group(1)));
        return ImageIO.read(new ByteArrayInputStream(
            MultiLayerSVGRenderer.rasterizeSvgToPng(svg, widthPx, heightPx)));
    }

    private static final int BLOCK = 4;

    /**
     * The fraction of the inked picture that differs, in 4 × 4 blocks averaged — the two outputs
     * antialias an edge differently, and that is noise; a missing object or a region filled by
     * the wrong rule changes whole blocks.
     */
    private static double difference(BufferedImage a, BufferedImage b) {
        assertEquals(a.getWidth(), b.getWidth());
        assertEquals(a.getHeight(), b.getHeight());
        long differing = 0, inked = 0;
        for (int y = 0; y + BLOCK <= a.getHeight(); y += BLOCK) {
            for (int x = 0; x + BLOCK <= a.getWidth(); x += BLOCK) {
                int[] p = average(a, x, y), q = average(b, x, y);
                if (p[3] == 0 && q[3] == 0) continue;
                inked++;
                int d = 0;
                for (int c = 0; c < 4; c++) d = Math.max(d, Math.abs(p[c] - q[c]));
                if (d > 48) differing++;
            }
        }
        assertTrue(inked > 100, "there is a picture to compare");
        return differing / (double) inked;
    }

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

    private static int count(String svg, String needle) {
        int n = 0;
        for (int i = svg.indexOf(needle); i >= 0; i = svg.indexOf(needle, i + 1)) n++;
        return n;
    }

    private static int elements(String svg) {
        return count(svg, "<path") + count(svg, "<circle") + count(svg, "<line") + count(svg, "<use")
            + count(svg, "<rect") + count(svg, "<polygon");
    }

    private static List<String> layerGroups(String svg) {
        List<String> groups = new ArrayList<>();
        Matcher m = Pattern.compile("<g class=\"layer\"[^>]*>").matcher(svg);
        while (m.find()) groups.add(m.group());
        return groups;
    }

    @Test
    void syntheticLayersRenderTheSamePicture() throws Exception {
        String plain = new MultiLayerSVGRenderer().render(layers());
        String optimized = new MultiLayerSVGRenderer().setBrowserOptimized(true).render(layers());
        assertNotEquals(plain, optimized, "the merged structure was used");

        double diff = difference(raster(plain, 2400), raster(optimized, 2400));
        System.out.printf("layer view, synthetic: %.3f%% differs%n", diff * 100);
        assertTrue(diff < 0.003, "merged output differs from the default on " + diff * 100 + "% of the picture");
    }

    @Test
    void arduinoRendersTheSamePicture() throws Exception {
        String plain = new MultiLayerSVGRenderer().render(arduino());
        String optimized = new MultiLayerSVGRenderer().setBrowserOptimized(true).render(arduino());

        double diff = difference(raster(plain, 2400), raster(optimized, 2400));
        System.out.printf("layer view, Arduino: %.3f%% differs, %d -> %d elements%n", diff * 100,
            elements(plain), elements(optimized));
        assertTrue(diff < 0.01, "merged output differs from the default on " + diff * 100 + "% of the picture");
        assertTrue(elements(optimized) * 10 < elements(plain), "an order of magnitude fewer elements");
    }

    /** The viewer shows, hides, recolours and fades a layer through its group; that must not move. */
    @Test
    void everyLayerKeepsItsGroup() {
        List<String> plain = layerGroups(new MultiLayerSVGRenderer().render(layers()));
        List<String> optimized = layerGroups(new MultiLayerSVGRenderer().setBrowserOptimized(true).render(layers()));
        assertEquals(3, plain.size());
        assertEquals(plain, optimized);
    }

    /**
     * Contours of one region that overlap fill even-odd between them, and SVG can say so: the
     * region is a path of its own. Resolved through {@code Area} instead, a plane of 46 contours
     * came back as 680 000 sliver subpaths — 31 MB of path data for a 0.9 MB layer.
     */
    @Test
    void overlappingContoursAreAnEvenOddPathNotSlivers() {
        String optimized = new MultiLayerSVGRenderer().setBrowserOptimized(true).render(layers());
        assertEquals(1, count(optimized, "fill-rule=\"evenodd\""));
        String plain = new MultiLayerSVGRenderer().render(layers());
        assertTrue(optimized.length() < plain.length(), "merging does not grow the document");
    }

    /** Hits are circles in a fill path, all wound one way, so overlapping hits add up. */
    @Test
    void drillHitsAreMerged() {
        String optimized = new MultiLayerSVGRenderer().setBrowserOptimized(true).render(layers());
        assertEquals(0, count(optimized, "<circle"));
        String drill = optimized.substring(optimized.indexOf("id=\"drill\""));
        assertEquals(1, count(drill, "stroke-linecap=\"round\""), "the slot, one stroke path for its tool");
        // Four hits, two of them overlapping, each a closed subpath of a fill path.
        assertEquals(4, count(drill, "z"));
    }

    /** Off by default, and what cannot be written merged is written as before. */
    @Test
    void defaultOutputIsUntouched() {
        String plain = new MultiLayerSVGRenderer().render(layers());
        assertEquals(plain, new MultiLayerSVGRenderer().setBrowserOptimized(false).render(layers()));
        MultiLayerSVGRenderer unflipped = new MultiLayerSVGRenderer().setBrowserOptimized(true);
        unflipped.setFlipY(false);
        MultiLayerSVGRenderer plainUnflipped = new MultiLayerSVGRenderer();
        plainUnflipped.setFlipY(false);
        assertEquals(plainUnflipped.render(layers()), unflipped.render(layers()));
    }

    /** Two documents in one page still do not share ids. */
    @Test
    void idPrefixApplies() {
        String optimized = new MultiLayerSVGRenderer().setBrowserOptimized(true).setIdPrefix("p-").render(layers());
        Matcher m = Pattern.compile(" id=\"([^\"]+)\"").matcher(optimized);
        while (m.find()) assertTrue(m.group(1).startsWith("p-"), m.group(1));
    }
}
