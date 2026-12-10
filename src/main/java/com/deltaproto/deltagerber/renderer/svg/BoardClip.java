package com.deltaproto.deltagerber.renderer.svg;

import com.deltaproto.deltagerber.model.drill.DrillDocument;
import com.deltaproto.deltagerber.model.drill.DrillHit;
import com.deltaproto.deltagerber.model.drill.DrillOperation;
import com.deltaproto.deltagerber.model.drill.DrillSlot;
import com.deltaproto.deltagerber.model.gerber.aperture.CircleAperture;
import com.deltaproto.deltagerber.model.gerber.operation.Flash;
import com.deltaproto.deltagerber.model.gerber.operation.GraphicsObject;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.FlatteningPathIterator;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The board with its holes in it, as the data of one non-zero path — the clip the
 * browser-optimised realistic view draws everything through.
 *
 * <p>The per-object output clips to the outline and then punches the drill program out with a
 * luminance mask, which costs the browser an offscreen buffer the size of the board on every
 * repaint. A clip path of a single {@code <path>} is geometry instead: no buffer, no second pass.
 *
 * <p>Nearly every hole is a circle lying wholly inside the board and touching no other hole, and
 * such a hole needs no boolean at all: written as one more subpath, wound against the material
 * around it, it cancels the winding there and nowhere else. Only what that argument does not
 * cover is subtracted geometrically — a hole straddling the routed edge (a mouse bite, which must
 * scallop it), holes that overlap each other (two cancelling subpaths over one spot would wind it
 * back in), and slots. On a typical board that is a handful of shapes out of thousands.
 */
final class BoardClip {

    private BoardClip() {}

    private static final double CONTAIN_MARGIN_MM = 1e-3;
    private static final double FLATNESS_MM = 1e-3;

    /**
     * @param board       the material, under the non-zero rule
     * @param boardPath   {@code board} as path data if the caller has it (kept verbatim while no
     *                    hole has to be subtracted geometrically), else null
     * @param drillLayers the set's drill layers, Excellon or Gerber X2
     */
    static String path(Shape board, String boardPath, List<MultiLayerSVGRenderer.Layer> drillLayers) {
        Map<Long, double[]> byCentre = new HashMap<>();   // x, y, r — the same hole twice is one hole
        List<Shape> others = new ArrayList<>();
        for (MultiLayerSVGRenderer.Layer layer : drillLayers) {
            if (layer.isDrill() && layer.getDrillDoc() != null) {
                collect(layer.getDrillDoc(), byCentre, others);
            } else if (layer.isGerber() && layer.getGerberDoc() != null) {
                for (GraphicsObject obj : layer.getGerberDoc().getObjects()) {
                    if (obj instanceof Flash && ((Flash) obj).getAperture() instanceof CircleAperture) {
                        Flash f = (Flash) obj;
                        double d = ((CircleAperture) f.getAperture()).getDiameter() * Math.abs(f.getScale());
                        addCircle(byCentre, f.getX(), f.getY(), d / 2);
                    } else {
                        Shape s = GerberShapes.of(obj);
                        if (s != null) others.add(s);
                    }
                }
            }
        }
        List<double[]> circles = new ArrayList<>(byCentre.values());
        circles.sort((a, b) -> a[0] != b[0] ? Double.compare(a[0], b[0]) : Double.compare(a[1], b[1]));
        int n = circles.size();
        boolean[] awkward = new boolean[n];
        boolean[] dropped = new boolean[n];

        double maxR = 0;
        for (double[] c : circles) maxR = Math.max(maxR, c[2]);
        for (int i = 0; i < n; i++) {
            double[] a = circles.get(i);
            for (int j = i + 1; j < n && circles.get(j)[0] - a[0] < a[2] + maxR; j++) {
                double[] b = circles.get(j);
                double reach = a[2] + b[2] + CONTAIN_MARGIN_MM;
                double dx = a[0] - b[0], dy = a[1] - b[1];
                if (dx * dx + dy * dy < reach * reach) {
                    awkward[i] = true;
                    awkward[j] = true;
                }
            }
        }
        List<Rectangle2D> otherBounds = new ArrayList<>();
        for (Shape s : others) otherBounds.add(s.getBounds2D());
        boolean anyAwkward = !others.isEmpty();
        for (int i = 0; i < n; i++) {
            double[] c = circles.get(i);
            double r = c[2] + CONTAIN_MARGIN_MM;
            Rectangle2D box = new Rectangle2D.Double(c[0] - r, c[1] - r, 2 * r, 2 * r);
            if (!awkward[i]) {
                for (Rectangle2D o : otherBounds) {
                    if (o.intersects(box)) {
                        awkward[i] = true;
                        break;
                    }
                }
            }
            if (!board.contains(box)) {
                if (board.intersects(box)) awkward[i] = true;
                else dropped[i] = true;     // off the board: nothing to punch
            }
            anyAwkward |= awkward[i] && !dropped[i];
        }

        StringBuilder d = new StringBuilder();
        Shape material = board;
        if (anyAwkward) {
            Path2D.Double cut = new Path2D.Double(Path2D.WIND_NON_ZERO);
            for (int i = 0; i < n; i++) {
                if (!awkward[i] || dropped[i]) continue;
                double[] c = circles.get(i);
                cut.append(new Ellipse2D.Double(c[0] - c[2], c[1] - c[2], 2 * c[2], 2 * c[2]), false);
            }
            for (Shape s : others) cut.append(s, false);
            Area area = new Area(board);
            area.subtract(new Area(cut));
            material = area;
            d.append(PathMerger.shapePath(area));
        } else {
            d.append(boardPath != null ? boardPath : PathMerger.shapePath(board));
        }

        // A clean hole cancels the winding of the material it sits in: wound the other way,
        // once per turn of that winding.
        double[][] edges = flatten(material);
        for (int i = 0; i < n; i++) {
            if (awkward[i] || dropped[i]) continue;
            double[] c = circles.get(i);
            int winding = winding(edges, c[0], c[1]);
            for (int k = Math.abs(winding); k > 0; k--) {
                PathMerger.circle(d, c[0], c[1], c[2], winding < 0);
            }
        }
        return d.toString();
    }

    private static void collect(DrillDocument doc, Map<Long, double[]> byCentre, List<Shape> others) {
        for (DrillOperation op : doc.getOperations()) {
            double diameter = op.getTool() != null ? op.getTool().getDiameter() : 0;
            if (diameter <= 0) continue;
            if (op instanceof DrillHit) {
                DrillHit hit = (DrillHit) op;
                addCircle(byCentre, hit.getX(), hit.getY(), diameter / 2);
            } else if (op instanceof DrillSlot) {
                DrillSlot slot = (DrillSlot) op;
                others.add(new BasicStroke((float) diameter, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    .createStrokedShape(new Line2D.Double(
                        slot.getStartX(), slot.getStartY(), slot.getEndX(), slot.getEndY())));
            }
        }
    }

    private static void addCircle(Map<Long, double[]> byCentre, double x, double y, double r) {
        if (r <= 0) return;
        long key = Math.round(x * 1e4) * 0x1_0000_0000L + Math.round(y * 1e4);
        double[] known = byCentre.get(key);
        if (known == null) byCentre.put(key, new double[] {x, y, r});
        else if (r > known[2]) known[2] = r;
    }

    /** Every edge of the shape as {x1, y1, x2, y2}, subpaths closed. */
    private static double[][] flatten(Shape shape) {
        List<double[]> edges = new ArrayList<>();
        double[] c = new double[6];
        double sx = 0, sy = 0, x = 0, y = 0;
        for (PathIterator it = new FlatteningPathIterator(shape.getPathIterator(null), FLATNESS_MM);
             !it.isDone(); it.next()) {
            switch (it.currentSegment(c)) {
                case PathIterator.SEG_MOVETO:
                    if (x != sx || y != sy) edges.add(new double[] {x, y, sx, sy});
                    sx = x = c[0];
                    sy = y = c[1];
                    break;
                case PathIterator.SEG_LINETO:
                    edges.add(new double[] {x, y, c[0], c[1]});
                    x = c[0];
                    y = c[1];
                    break;
                default:
                    if (x != sx || y != sy) edges.add(new double[] {x, y, sx, sy});
                    x = sx;
                    y = sy;
            }
        }
        if (x != sx || y != sy) edges.add(new double[] {x, y, sx, sy});
        return edges.toArray(new double[0][]);
    }

    /** Winding number of the edges about a point: positive counter-clockwise in a Y-up frame. */
    private static int winding(double[][] edges, double px, double py) {
        int winding = 0;
        for (double[] e : edges) {
            double y1 = e[1], y2 = e[3];
            if (y1 <= py) {
                if (y2 > py && cross(e, px, py) > 0) winding++;
            } else if (y2 <= py && cross(e, px, py) < 0) {
                winding--;
            }
        }
        return winding;
    }

    private static double cross(double[] e, double px, double py) {
        return (e[2] - e[0]) * (py - e[1]) - (px - e[0]) * (e[3] - e[1]);
    }
}
