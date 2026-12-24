package com.deltaproto.deltagerber.renderer.svg;

import com.deltaproto.deltagerber.model.gerber.BoundingBox;
import com.deltaproto.deltagerber.model.gerber.aperture.Aperture;
import com.deltaproto.deltagerber.model.gerber.aperture.CircleAperture;
import com.deltaproto.deltagerber.model.gerber.aperture.MacroAperture;
import com.deltaproto.deltagerber.model.gerber.aperture.ObroundAperture;
import com.deltaproto.deltagerber.model.gerber.aperture.PolygonAperture;
import com.deltaproto.deltagerber.model.gerber.aperture.RectangleAperture;
import com.deltaproto.deltagerber.model.gerber.operation.Arc;
import com.deltaproto.deltagerber.model.gerber.operation.Contour;
import com.deltaproto.deltagerber.model.gerber.operation.Draw;
import com.deltaproto.deltagerber.model.gerber.operation.Flash;
import com.deltaproto.deltagerber.model.gerber.operation.GraphicsObject;
import com.deltaproto.deltagerber.model.gerber.operation.Region;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Writes a run of same-coloured Gerber objects as a handful of {@code <path>} elements instead
 * of one element each — what the browser-optimised realistic view is made of.
 *
 * <p>A browser pays per element: a DOM node, a style, a layout object, a paint record. A copper
 * layer is tens of thousands of objects, and almost all of that cost buys nothing, because the
 * layer is one colour. So everything filled goes into one path, and every round stroke into one
 * path per width.
 *
 * <p><b>One fill path means non-zero winding and one orientation.</b> Two overlapping subpaths
 * wound opposite ways cancel under the non-zero rule, so every shape is written counter-clockwise
 * (positive shoelace area in the Gerber frame) with its holes clockwise: overlaps then union,
 * and a hole still shows whatever another shape puts in it. A mirrored flash and a region drawn
 * clockwise are reversed on the way out. A region of several contours, which the
 * per-object output fills even-odd, is written contour by contour while they keep clear of each
 * other and resolved as geometry where they do not.
 *
 * <p><b>Paths are bucketed on a grid</b>, by the centre of each object. A single path holding a
 * whole layer would be culled as one object — zoomed in on a corner, the browser would still walk
 * every segment of the board for every tile it rasterises. A few hundred objects per path keeps
 * the element count three orders below the per-object output and leaves culling something to cull.
 *
 * <p>Coordinates are written in units of 10 nm, relative, with trailing zeros dropped. Deltas are
 * taken between the rounded values, so a chain of relative moves lands exactly where the absolute
 * coordinates would.
 *
 * <p>In {@code fillOnly} mode strokes become their outlines and nothing is bucketed: the result is
 * a single fill path, which is what a {@code <clipPath>} needs to stay a geometric clip.
 */
final class PathMerger {

    /** An object this writer cannot express as pure fill geometry; the caller falls back. */
    static final class UnsupportedObjectException extends RuntimeException {
        UnsupportedObjectException(String message) {
            super(message, null, false, false);
        }
    }

    private static final double UNITS_PER_MM = 1e5;
    private static final int TARGET_OBJECTS_PER_CELL = 400;
    private static final int MAX_CELLS_PER_AXIS = 12;
    /** Sagitta a stroked arc is flattened to before it is outlined, mm. */
    private static final double ARC_OUTLINE_FLATNESS_MM = 0.002;
    /** How far a dropped vertex may lie from the outline that replaces it: 1.5 µm, in 10 nm. */
    private static final double SIMPLIFY_UNITS = 150;

    /** A region written whole is written as the default output writes it, under the same Y flip. */
    private static final SvgOptions EVEN_ODD_OPTIONS = SvgOptions.exact().setFlipY(true);

    private final boolean fillOnly;
    private final Function<GraphicsObject, String> fallback;
    private final Bucket[] grid;
    private final int cells;
    private final double originX, originY, cellW, cellH;
    private final Map<Aperture, Template> templates = new IdentityHashMap<>();
    private boolean usedFallback;

    private static final class Bucket {
        Pen fill;
        TreeMap<Long, Pen> strokes;
        StringBuilder extra;
    }

    /**
     * @param extent   bounds of everything that will be added, for the grid; may be invalid
     * @param count    how many objects will be added
     * @param fillOnly write strokes as outlines, into one unbucketed fill path
     * @param fallback renders an object this writer has no geometry for (a block-aperture flash)
     *                 as an element of its own; null to throw {@link UnsupportedObjectException}
     */
    PathMerger(BoundingBox extent, int count, boolean fillOnly, Function<GraphicsObject, String> fallback) {
        this.fillOnly = fillOnly;
        this.fallback = fallback;
        boolean gridded = !fillOnly && extent != null && extent.isValid()
            && extent.getWidth() > 0 && extent.getHeight() > 0;
        this.cells = gridded
            ? Math.max(1, Math.min(MAX_CELLS_PER_AXIS,
                (int) Math.ceil(Math.sqrt(count / (double) TARGET_OBJECTS_PER_CELL))))
            : 1;
        this.originX = gridded ? extent.getMinX() : 0;
        this.originY = gridded ? extent.getMinY() : 0;
        this.cellW = gridded ? extent.getWidth() / cells : 1;
        this.cellH = gridded ? extent.getHeight() / cells : 1;
        this.grid = new Bucket[cells * cells];
    }

    /** Merge {@code objects} and write them at {@code indent}; colour is {@code currentColor}. */
    static boolean write(StringBuilder svg, List<GraphicsObject> objects, String indent,
                         Function<GraphicsObject, String> fallback) {
        BoundingBox extent = new BoundingBox();
        for (GraphicsObject obj : objects) {
            BoundingBox b = obj.getBoundingBox();
            if (b != null && b.isValid()) extent.include(b);
        }
        PathMerger merger = new PathMerger(extent, objects.size(), false, fallback);
        for (GraphicsObject obj : objects) merger.add(obj);
        merger.writeTo(svg, indent);
        return merger.usedFallback;
    }

    /** {@code objects} as the data of one non-zero fill path; empty when they ink nothing. */
    static String fillPath(List<GraphicsObject> objects) {
        PathMerger merger = new PathMerger(null, objects.size(), true, null);
        for (GraphicsObject obj : objects) merger.add(obj);
        Bucket b = merger.grid[0];
        return b == null || b.fill == null ? "" : b.fill.data().toString();
    }

    /** A Java2D shape (non-zero or already resolved, as an {@link Area} is) as path data. */
    static String shapePath(Shape shape) {
        return shapePath(shape, false);
    }

    /**
     * As {@link #shapePath(Shape)}; with {@code normalize} the shape is written counter-clockwise
     * with its holes clockwise, so it can join other shapes in one non-zero path.
     */
    static String shapePath(Shape shape, boolean normalize) {
        Pen pen = new Pen();
        emit(pen, Template.of(shape, normalize), null, false);
        return pen.data().toString();
    }

    /** True when some object was written by the fallback and so references an aperture def. */
    boolean usedFallback() {
        return usedFallback;
    }

    void add(GraphicsObject obj) {
        if (obj instanceof Flash) {
            addFlash((Flash) obj);
        } else if (obj instanceof Draw) {
            addDraw((Draw) obj);
        } else if (obj instanceof Arc) {
            addArc((Arc) obj);
        } else if (obj instanceof Region) {
            addRegion((Region) obj);
        } else {
            addFallback(obj);
        }
    }

    void writeTo(StringBuilder svg, String indent) {
        boolean anyFill = false, anyStroke = false;
        for (Bucket b : grid) {
            if (b == null) continue;
            anyFill |= b.fill != null && !b.fill.isEmpty() || b.extra != null;
            anyStroke |= b.strokes != null;
        }
        if (anyFill) {
            svg.append(indent).append("<g fill=\"currentColor\" stroke=\"none\">\n");
            for (Bucket b : grid) {
                if (b == null) continue;
                if (b.fill != null && !b.fill.isEmpty()) {
                    svg.append(indent).append("  <path d=\"").append(b.fill.data()).append("\"/>\n");
                }
                if (b.extra != null) svg.append(b.extra);
            }
            svg.append(indent).append("</g>\n");
        }
        if (anyStroke) {
            svg.append(indent).append("<g fill=\"none\" stroke=\"currentColor\">\n");
            for (Bucket b : grid) {
                if (b == null || b.strokes == null) continue;
                for (Map.Entry<Long, Pen> e : b.strokes.entrySet()) {
                    svg.append(indent).append("  <path stroke-width=\"");
                    number(svg, e.getKey());
                    svg.append("\" d=\"").append(e.getValue().data()).append("\"/>\n");
                }
            }
            svg.append(indent).append("</g>\n");
        }
    }

    // ---- objects ---------------------------------------------------------------------------

    private void addFlash(Flash f) {
        Aperture ap = f.getAperture();
        double scale = f.getScale();
        boolean plain = f.getRotation() == 0 && scale == 1.0 && !f.isMirrorX() && !f.isMirrorY();
        if (ap instanceof CircleAperture) {
            CircleAperture c = (CircleAperture) ap;
            double s = Math.abs(scale);
            if (c.getDiameter() * s <= 0) return;
            Pen pen = fillPen(f);
            circle(pen, f.getX(), f.getY(), c.getDiameter() / 2 * s, true);
            if (c.hasHole()) circle(pen, f.getX(), f.getY(), c.getHoleDiameter() / 2 * s, false);
            return;
        }
        if (plain && ap instanceof RectangleAperture) {
            RectangleAperture r = (RectangleAperture) ap;
            if (r.getWidth() <= 0 || r.getHeight() <= 0) return;
            Pen pen = fillPen(f);
            long x0 = units(f.getX() - r.getWidth() / 2), x1 = units(f.getX() + r.getWidth() / 2);
            long y0 = units(f.getY() - r.getHeight() / 2), y1 = units(f.getY() + r.getHeight() / 2);
            pen.moveTo(x0, y0);
            pen.lineTo(x1, y0);
            pen.lineTo(x1, y1);
            pen.lineTo(x0, y1);
            pen.close();
            if (r.hasHole()) circle(pen, f.getX(), f.getY(), r.getHoleDiameter() / 2, false);
            return;
        }
        if (plain && ap instanceof ObroundAperture) {
            ObroundAperture o = (ObroundAperture) ap;
            if (o.getWidth() <= 0 || o.getHeight() <= 0) return;
            Pen pen = fillPen(f);
            double r = Math.min(o.getWidth(), o.getHeight()) / 2;
            double fx = (o.getWidth() - 2 * r) / 2, fy = (o.getHeight() - 2 * r) / 2;
            capsule(pen, f.getX() - fx, f.getY() - fy, f.getX() + fx, f.getY() + fy, r);
            if (o.hasHole()) circle(pen, f.getX(), f.getY(), o.getHoleDiameter() / 2, false);
            return;
        }
        Template template = templates.get(ap);
        if (template == null && !templates.containsKey(ap)) {
            Shape shape = apertureShape(ap);
            template = shape == null ? null : Template.of(shape, true);
            templates.put(ap, template);
        }
        if (template == null) {
            addFallback(f);
            return;
        }
        // The same placement the per-object output states on its <use>: translate, mirror,
        // rotate, scale.
        AffineTransform at = AffineTransform.getTranslateInstance(f.getX(), f.getY());
        if (f.isMirrorX() || f.isMirrorY()) at.scale(f.isMirrorX() ? -1 : 1, f.isMirrorY() ? -1 : 1);
        if (f.getRotation() != 0) at.rotate(Math.toRadians(f.getRotation()));
        if (scale != 1.0) at.scale(scale, scale);
        emit(fillPen(f), template, at, at.getDeterminant() < 0);
    }

    private static Shape apertureShape(Aperture ap) {
        Shape outer;
        double hole = 0;
        if (ap instanceof RectangleAperture) {
            RectangleAperture r = (RectangleAperture) ap;
            outer = new Rectangle2D.Double(-r.getWidth() / 2, -r.getHeight() / 2, r.getWidth(), r.getHeight());
            hole = r.getHoleDiameter();
        } else if (ap instanceof ObroundAperture) {
            ObroundAperture o = (ObroundAperture) ap;
            double d = Math.min(o.getWidth(), o.getHeight());
            outer = new RoundRectangle2D.Double(-o.getWidth() / 2, -o.getHeight() / 2,
                o.getWidth(), o.getHeight(), d, d);
            hole = o.getHoleDiameter();
        } else if (ap instanceof PolygonAperture) {
            PolygonAperture p = (PolygonAperture) ap;
            if (p.getNumVertices() < 3) return null;
            Path2D.Double path = new Path2D.Double();
            double r = p.getOuterDiameter() / 2, rot = Math.toRadians(p.getRotation());
            for (int i = 0; i < p.getNumVertices(); i++) {
                double a = rot + 2 * Math.PI * i / p.getNumVertices();
                if (i == 0) path.moveTo(r * Math.cos(a), r * Math.sin(a));
                else path.lineTo(r * Math.cos(a), r * Math.sin(a));
            }
            path.closePath();
            outer = path;
            hole = p.getHoleDiameter();
        } else if (ap instanceof MacroAperture) {
            return ((MacroAperture) ap).getShape();
        } else {
            return null;
        }
        if (hole <= 0) return outer;
        Area area = new Area(outer);
        area.subtract(new Area(new Ellipse2D.Double(-hole / 2, -hole / 2, hole, hole)));
        return area;
    }

    private void addDraw(Draw d) {
        Aperture ap = d.getAperture();
        if (!(ap instanceof CircleAperture)) {
            // A rectangle swept along a line: the hull of the rectangle at both ends, as the
            // per-object output draws it.
            BoundingBox b = ap.getBoundingBox();
            if (!b.isValid()) return;
            List<double[]> hull = SvgPathUtils.sweptRectangle(d.getStartX(), d.getStartY(),
                d.getEndX(), d.getEndY(), b.getWidth() * d.getStrokeScale(), b.getHeight() * d.getStrokeScale());
            if (hull.size() < 3) return;
            polygon(fillPen(d), hull);
            return;
        }
        double width = ((CircleAperture) ap).getDiameter() * d.getStrokeScale();
        if (width <= 0) return;
        long x1 = units(d.getStartX()), y1 = units(d.getStartY());
        long x2 = units(d.getEndX()), y2 = units(d.getEndY());
        if (x1 == x2 && y1 == y2) {
            // A dot. As a zero-length stroke it depends on the renderer drawing caps on one.
            circle(fillPen(d), d.getStartX(), d.getStartY(), width / 2, true);
            return;
        }
        if (fillOnly) {
            capsule(fillPen(d), d.getStartX(), d.getStartY(), d.getEndX(), d.getEndY(), width / 2);
            return;
        }
        Pen pen = strokePen(d, width);
        if (!pen.at(x1, y1)) pen.moveTo(x1, y1);
        pen.lineTo(x2, y2);
    }

    private void addArc(Arc a) {
        if (!(a.getAperture() instanceof CircleAperture)) return;   // drawn with no width
        double width = ((CircleAperture) a.getAperture()).getDiameter() * a.getStrokeScale();
        if (width <= 0) return;
        double r = a.getRadius();
        if (fillOnly) {
            Path2D.Double path = new Path2D.Double();
            path.moveTo(a.getStartX(), a.getStartY());
            double start = Math.atan2(a.getStartY() - a.getCenterY(), a.getStartX() - a.getCenterX());
            double sweep = sweep(a.getStartX(), a.getStartY(), a.getEndX(), a.getEndY(),
                a.getCenterX(), a.getCenterY(), a.isClockwise());
            int steps = arcSteps(r, sweep);
            for (int i = 1; i <= steps; i++) {
                double ang = start + sweep * i / steps;
                path.lineTo(a.getCenterX() + r * Math.cos(ang), a.getCenterY() + r * Math.sin(ang));
            }
            Shape outline = new BasicStroke((float) width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                .createStrokedShape(path);
            emit(fillPen(a), Template.of(new Area(outline), true), null, false);
            return;
        }
        Pen pen = strokePen(a, width);
        long x1 = units(a.getStartX()), y1 = units(a.getStartY());
        if (!pen.at(x1, y1)) pen.moveTo(x1, y1);
        arc(pen, a.getStartX(), a.getStartY(), a.getEndX(), a.getEndY(),
            a.getCenterX(), a.getCenterY(), a.isClockwise());
    }

    private void addRegion(Region region) {
        // The parser leaves an empty trailing contour on a region closed by a move; it inks
        // nothing and must not make a plain region look like a compound one.
        List<Contour> contours = new ArrayList<>(region.getContours().size());
        for (Contour c : region.getContours()) {
            if (c.getSegments().size() >= 2) contours.add(c);
        }
        if (contours.isEmpty()) return;
        if (contours.size() == 1) {
            contour(fillPen(region), contours.get(0));
            return;
        }
        // Several contours fill even-odd among themselves. Contours that keep clear of each
        // other are simply separate shapes — the usual case, an Altium region of many pads —
        // and where two could overlap the even-odd result is resolved as geometry.
        Pen pen = fillPen(region);
        if (!boundsOverlap(contours)) {
            for (Contour c : contours) contour(pen, c);
            return;
        }
        // Where they do overlap the even-odd rule is the answer, and SVG can say that itself:
        // the region becomes a path of its own, arcs intact. Only a caller that needs one
        // non-zero path (a clip, a boolean) has it resolved as geometry — Area returns such a
        // region as scanline slivers, and one plane of 46 contours came back as 680 000
        // subpaths, 31 MB of path data against 0.9 MB.
        if (!fillOnly) {
            StringBuilder d = new StringBuilder();
            for (Contour c : contours) d.append(c.toSvgPath(EVEN_ODD_OPTIONS)).append(' ');
            Bucket b = bucket(region);
            if (b.extra == null) b.extra = new StringBuilder();
            b.extra.append("      <path fill-rule=\"evenodd\" d=\"").append(d.toString().trim()).append("\"/>\n");
            return;
        }
        Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for (Contour c : contours) appendFlattened(path, c);
        emit(pen, Template.of(new Area(path), true), null, false);
    }

    private static boolean boundsOverlap(List<Contour> contours) {
        int n = contours.size();
        BoundingBox[] boxes = new BoundingBox[n];
        for (int i = 0; i < n; i++) boxes[i] = contours.get(i).getBoundingBox();
        for (int i = 0; i < n; i++) {
            BoundingBox a = boxes[i];
            if (!a.isValid()) return true;
            for (int j = i + 1; j < n; j++) {
                BoundingBox b = boxes[j];
                if (!b.isValid() || (a.getMinX() <= b.getMaxX() && b.getMinX() <= a.getMaxX()
                        && a.getMinY() <= b.getMaxY() && b.getMinY() <= a.getMaxY())) {
                    return true;
                }
            }
        }
        return false;
    }

    private void addFallback(GraphicsObject obj) {
        if (fallback == null) {
            throw new UnsupportedObjectException("no fill geometry for " + obj);
        }
        String svg = fallback.apply(obj);
        if (svg == null || svg.isEmpty()) return;
        usedFallback = true;
        Bucket b = bucket(obj);
        if (b.extra == null) b.extra = new StringBuilder();
        b.extra.append("      ").append(svg).append('\n');
    }

    // ---- geometry --------------------------------------------------------------------------

    /** A full circle: counter-clockwise when {@code positive}, clockwise for a hole. */
    private static void circle(Pen pen, double cx, double cy, double radius, boolean positive) {
        long r = units(radius);
        if (r <= 0) return;
        long x = units(cx), y = units(cy);
        pen.moveTo(x + r, y);
        pen.arcTo(r, true, positive, x - r, y);
        pen.arcTo(r, true, positive, x + r, y);
        pen.close();
    }

    /** {@link #circle} as path data, for a caller assembling a path of its own. */
    static void circle(StringBuilder d, double cx, double cy, double radius, boolean positive) {
        Pen pen = new Pen();
        circle(pen, cx, cy, radius, positive);
        d.append(pen.data());
    }

    /** A disc of {@code radius} swept from one point to the other, counter-clockwise. */
    private static void capsule(Pen pen, double x1, double y1, double x2, double y2, double radius) {
        double dx = x2 - x1, dy = y2 - y1, len = Math.hypot(dx, dy);
        if (len < 1e-9) {
            circle(pen, x1, y1, radius, true);
            return;
        }
        double nx = -dy / len * radius, ny = dx / len * radius;   // left of the direction of travel
        long r = units(radius);
        pen.moveTo(units(x1 - nx), units(y1 - ny));
        pen.lineTo(units(x2 - nx), units(y2 - ny));
        pen.arcTo(r, false, true, units(x2 + nx), units(y2 + ny));
        pen.lineTo(units(x1 + nx), units(y1 + ny));
        pen.arcTo(r, false, true, units(x1 - nx), units(y1 - ny));
        pen.close();
    }

    private static void polygon(Pen pen, List<double[]> points) {
        double area = 0;
        for (int i = 0, n = points.size(); i < n; i++) {
            double[] p = points.get(i), q = points.get((i + 1) % n);
            area += p[0] * q[1] - q[0] * p[1];
        }
        int n = points.size();
        for (int i = 0; i < n; i++) {
            double[] p = points.get(area >= 0 ? i : n - 1 - i);
            if (i == 0) pen.moveTo(units(p[0]), units(p[1]));
            else pen.lineTo(units(p[0]), units(p[1]));
        }
        pen.close();
    }

    /** One region contour, reversed if it was drawn clockwise. */
    private static void contour(Pen pen, Contour c) {
        List<Contour.ContourSegment> segs = c.getSegments();
        int n = segs.size();
        if (n == 0) return;
        double[] px = new double[n + 1], py = new double[n + 1];
        px[0] = c.getStartX();
        py[0] = c.getStartY();
        double area = 0;
        for (int i = 1; i <= n; i++) {
            Contour.ContourSegment s = segs.get(i - 1);
            px[i] = s.getX();
            py[i] = s.getY();
            double lastX = px[i - 1], lastY = py[i - 1];
            if (s.isArc()) {
                // Enough of the arc for the sign of the area to be the contour's, not the chord's.
                double r = Math.hypot(lastX - s.getCenterX(), lastY - s.getCenterY());
                double start = Math.atan2(lastY - s.getCenterY(), lastX - s.getCenterX());
                double sweep = sweep(lastX, lastY, px[i], py[i], s.getCenterX(), s.getCenterY(), s.isClockwise());
                int steps = Math.max(1, (int) Math.ceil(Math.abs(sweep) / (Math.PI / 8)));
                for (int k = 1; k < steps; k++) {
                    double ang = start + sweep * k / steps;
                    double x = s.getCenterX() + r * Math.cos(ang), y = s.getCenterY() + r * Math.sin(ang);
                    area += lastX * y - x * lastY;
                    lastX = x;
                    lastY = y;
                }
            }
            area += lastX * py[i] - px[i] * lastY;
        }
        area += px[n] * py[0] - px[0] * py[n];
        if (area >= 0) {
            pen.moveTo(units(px[0]), units(py[0]));
            for (int i = 1; i <= n; i++) {
                Contour.ContourSegment s = segs.get(i - 1);
                if (s.isArc()) {
                    arc(pen, px[i - 1], py[i - 1], px[i], py[i], s.getCenterX(), s.getCenterY(), s.isClockwise());
                } else {
                    pen.lineTo(units(px[i]), units(py[i]));
                }
            }
        } else {
            pen.moveTo(units(px[n]), units(py[n]));
            for (int i = n; i >= 1; i--) {
                Contour.ContourSegment s = segs.get(i - 1);
                if (s.isArc()) {
                    arc(pen, px[i], py[i], px[i - 1], py[i - 1], s.getCenterX(), s.getCenterY(), !s.isClockwise());
                } else {
                    pen.lineTo(units(px[i - 1]), units(py[i - 1]));
                }
            }
        }
        pen.close();
    }

    private static void appendFlattened(Path2D path, Contour c) {
        path.moveTo(c.getStartX(), c.getStartY());
        double x = c.getStartX(), y = c.getStartY();
        for (Contour.ContourSegment s : c.getSegments()) {
            if (s.isArc()) {
                double r = Math.hypot(x - s.getCenterX(), y - s.getCenterY());
                double start = Math.atan2(y - s.getCenterY(), x - s.getCenterX());
                double sweep = sweep(x, y, s.getX(), s.getY(), s.getCenterX(), s.getCenterY(), s.isClockwise());
                int steps = arcSteps(r, sweep);
                for (int i = 1; i < steps; i++) {
                    double ang = start + sweep * i / steps;
                    path.lineTo(s.getCenterX() + r * Math.cos(ang), s.getCenterY() + r * Math.sin(ang));
                }
            }
            path.lineTo(s.getX(), s.getY());
            x = s.getX();
            y = s.getY();
        }
        path.closePath();
    }

    /** Signed sweep of a Gerber arc in radians: positive counter-clockwise, never zero. */
    private static double sweep(double sx, double sy, double ex, double ey,
                                double cx, double cy, boolean clockwise) {
        double start = Math.atan2(sy - cy, sx - cx), end = Math.atan2(ey - cy, ex - cx);
        double sweep = clockwise ? start - end : end - start;
        if (sweep <= 0) sweep += 2 * Math.PI;
        return clockwise ? -sweep : sweep;
    }

    private static int arcSteps(double radius, double sweep) {
        if (radius <= ARC_OUTLINE_FLATNESS_MM) return 4;
        double step = 2 * Math.acos(1 - ARC_OUTLINE_FLATNESS_MM / radius);
        return Math.max(2, Math.min(720, (int) Math.ceil(Math.abs(sweep) / step)));
    }

    /**
     * A Gerber arc from the pen's position. The sweep flag is the Y-up one: the viewport's flip
     * turns an SVG-clockwise arc into the counter-clockwise one the file means.
     */
    private static void arc(Pen pen, double sx, double sy, double ex, double ey,
                            double cx, double cy, boolean clockwise) {
        double radius = Math.hypot(sx - cx, sy - cy);
        long r = units(radius);
        if (r <= 0) {
            pen.lineTo(units(ex), units(ey));
            return;
        }
        if (SvgPathUtils.isFullCircleArc(sx, sy, ex, ey, radius)) {
            // An arc command whose ends coincide draws nothing; go by way of the antipode.
            pen.arcTo(r, false, !clockwise, units(2 * cx - sx), units(2 * cy - sy));
            pen.arcTo(r, false, !clockwise, units(ex), units(ey));
            return;
        }
        double sweep = Math.abs(sweep(sx, sy, ex, ey, cx, cy, clockwise));
        long tx = units(ex), ty = units(ey);
        if (pen.at(tx, ty)) {
            // Distinct ends that round to one point: a sliver of arc, or all but a sliver.
            if (sweep > Math.PI) {
                pen.arcTo(r, false, !clockwise, units(2 * cx - sx), units(2 * cy - sy));
                pen.arcTo(r, false, !clockwise, tx, ty);
            }
            return;
        }
        pen.arcTo(r, sweep > Math.PI, !clockwise, tx, ty);
    }

    // ---- shapes as reusable templates ------------------------------------------------------

    /** A Java2D outline, kept as segments so each flash only has to transform points. */
    private static final class Template {
        final List<int[]> types = new ArrayList<>();      // per subpath: segment types
        final List<double[]> points = new ArrayList<>();  // per subpath: start, then segment points

        /**
         * @param normalize orient the largest subpath counter-clockwise (and with it the rest);
         *                  off for a shape whose winding is already the caller's business
         */
        static Template of(Shape shape, boolean normalize) {
            Template t = new Template();
            List<Integer> segs = new ArrayList<>();
            List<Double> pts = new ArrayList<>();
            double[] c = new double[6];
            for (PathIterator it = shape.getPathIterator(null); !it.isDone(); it.next()) {
                int type = it.currentSegment(c);
                if (type == PathIterator.SEG_MOVETO) {
                    t.flush(segs, pts);
                    pts.add(c[0]);
                    pts.add(c[1]);
                } else if (type == PathIterator.SEG_CLOSE) {
                    t.flush(segs, pts);
                } else if (!pts.isEmpty()) {
                    int count = type == PathIterator.SEG_LINETO ? 1 : type == PathIterator.SEG_QUADTO ? 2 : 3;
                    segs.add(type);
                    for (int i = 0; i < count * 2; i++) pts.add(c[i]);
                }
            }
            t.flush(segs, pts);
            if (normalize && !t.points.isEmpty()) {
                double dominant = 0;
                for (double[] p : t.points) {
                    double a = shoelace(p);
                    if (Math.abs(a) > Math.abs(dominant)) dominant = a;
                }
                t.reversed = dominant < 0;
            }
            return t;
        }

        boolean reversed;

        private void flush(List<Integer> segs, List<Double> pts) {
            if (!segs.isEmpty()) {
                int[] ty = new int[segs.size()];
                for (int i = 0; i < ty.length; i++) ty[i] = segs.get(i);
                double[] p = new double[pts.size()];
                for (int i = 0; i < p.length; i++) p[i] = pts.get(i);
                types.add(ty);
                points.add(p);
            }
            segs.clear();
            pts.clear();
        }

        private static double shoelace(double[] p) {
            double area = 0;
            int n = p.length / 2;
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                area += p[2 * i] * p[2 * j + 1] - p[2 * j] * p[2 * i + 1];
            }
            return area;
        }
    }

    private static void emit(Pen pen, Template t, AffineTransform at, boolean flipped) {
        boolean reverse = t.reversed ^ flipped;
        for (int s = 0; s < t.types.size(); s++) {
            int[] types = t.types.get(s);
            double[] src = t.points.get(s);
            double[] p = src;
            if (at != null) {
                p = new double[src.length];
                at.transform(src, 0, p, 0, src.length / 2);
            }
            if (!reverse) {
                pen.moveTo(units(p[0]), units(p[1]));
                int i = 2;
                for (int type : types) {
                    if (type == PathIterator.SEG_LINETO) {
                        pen.lineTo(units(p[i]), units(p[i + 1]));
                        i += 2;
                    } else if (type == PathIterator.SEG_QUADTO) {
                        pen.quadTo(units(p[i]), units(p[i + 1]), units(p[i + 2]), units(p[i + 3]));
                        i += 4;
                    } else {
                        pen.cubicTo(units(p[i]), units(p[i + 1]), units(p[i + 2]), units(p[i + 3]),
                            units(p[i + 4]), units(p[i + 5]));
                        i += 6;
                    }
                }
            } else {
                // Each segment backwards: its control points in reverse, ending where it began.
                int i = p.length;
                pen.moveTo(units(p[i - 2]), units(p[i - 1]));
                for (int k = types.length - 1; k >= 0; k--) {
                    int type = types[k];
                    if (type == PathIterator.SEG_LINETO) {
                        i -= 2;
                        pen.lineTo(units(p[i - 2]), units(p[i - 1]));
                    } else if (type == PathIterator.SEG_QUADTO) {
                        i -= 4;
                        pen.quadTo(units(p[i]), units(p[i + 1]), units(p[i - 2]), units(p[i - 1]));
                    } else {
                        i -= 6;
                        pen.cubicTo(units(p[i + 2]), units(p[i + 3]), units(p[i]), units(p[i + 1]),
                            units(p[i - 2]), units(p[i - 1]));
                    }
                }
            }
            pen.close();
        }
    }

    // ---- buckets and pens ------------------------------------------------------------------

    private Bucket bucket(GraphicsObject obj) {
        int index = 0;
        if (cells > 1) {
            BoundingBox b = obj.getBoundingBox();
            if (b != null && b.isValid()) {
                int cx = cell((b.getMinX() + b.getMaxX()) / 2, originX, cellW);
                int cy = cell((b.getMinY() + b.getMaxY()) / 2, originY, cellH);
                index = cy * cells + cx;
            }
        }
        Bucket bucket = grid[index];
        if (bucket == null) {
            bucket = new Bucket();
            grid[index] = bucket;
        }
        return bucket;
    }

    private int cell(double v, double origin, double size) {
        int i = (int) ((v - origin) / size);
        return Math.max(0, Math.min(cells - 1, i));
    }

    private Pen fillPen(GraphicsObject obj) {
        Bucket b = bucket(obj);
        if (b.fill == null) b.fill = new Pen();
        return b.fill;
    }

    private Pen strokePen(GraphicsObject obj, double width) {
        Bucket b = bucket(obj);
        if (b.strokes == null) b.strokes = new TreeMap<>();
        return b.strokes.computeIfAbsent(units(width), k -> new Pen());
    }

    private static long units(double mm) {
        return Math.round(mm * UNITS_PER_MM);
    }

    /** A value in 10 nm units as millimetres, without trailing zeros. */
    static void number(StringBuilder out, long units) {
        if (units < 0) {
            out.append('-');
            units = -units;
        }
        long whole = units / 100000, frac = units % 100000;
        out.append(whole);
        if (frac == 0) return;
        out.append('.');
        int digits = 5;
        while (frac % 10 == 0) {
            frac /= 10;
            digits--;
        }
        String f = Long.toString(frac);
        for (int i = f.length(); i < digits; i++) out.append('0');
        out.append(f);
    }

    /**
     * Path data under construction, with the current point in 10 nm units.
     *
     * <p>Straight runs are held back and thinned before they are written: a vertex nearer than
     * {@link #SIMPLIFY_UNITS} to the line through the vertices kept either side of it is dropped
     * (Douglas–Peucker). CAD tools flatten glyphs and pour edges into segments a few micrometres
     * long — one Altium legend here is 758 000 of them, median 10 µm — and every one is an edge
     * the rasteriser walks for every tile, to move the outline by less than a pixel at any zoom
     * a board is looked at.
     */
    private static final class Pen {
        private final StringBuilder d = new StringBuilder();
        long x, y;
        boolean placed;
        private long[] runX = new long[16], runY = new long[16];
        private int run;

        /** The finished path data. */
        StringBuilder data() {
            flush();
            return d;
        }

        boolean isEmpty() {
            return run == 0 && d.length() == 0;
        }

        boolean at(long px, long py) {
            return placed && x == px && y == py;
        }

        void moveTo(long nx, long ny) {
            flush();
            d.append('M');
            number(d, nx);
            d.append(' ');
            number(d, ny);
            set(nx, ny);
        }

        void lineTo(long nx, long ny) {
            if (nx == x && ny == y) return;
            if (run == runX.length) {
                runX = java.util.Arrays.copyOf(runX, run * 2);
                runY = java.util.Arrays.copyOf(runY, run * 2);
            }
            runX[run] = nx;
            runY[run] = ny;
            run++;
            x = nx;
            y = ny;
            placed = true;
        }

        /** Write the held-back run, thinned. The pen is at its last point throughout. */
        private void flush() {
            if (run == 0) return;
            int n = run;
            run = 0;
            // The run starts at the point before its first vertex: the last one written.
            long px = lastX, py = lastY;
            if (n > 1) {
                boolean[] keep = new boolean[n];
                keep[n - 1] = true;
                int[] stack = new int[64];
                int top = 0;
                stack[top++] = -1;
                stack[top++] = n - 1;
                while (top > 0) {
                    int hi = stack[--top], lo = stack[--top];
                    if (hi - lo < 2) continue;
                    long ax = lo < 0 ? px : runX[lo], ay = lo < 0 ? py : runY[lo];
                    long bx = runX[hi], by = runY[hi];
                    double dx = bx - ax, dy = by - ay, len2 = dx * dx + dy * dy;
                    double worst = -1;
                    int at = -1;
                    for (int i = lo + 1; i < hi; i++) {
                        double ex = runX[i] - ax, ey = runY[i] - ay, dist2;
                        if (len2 == 0) {
                            dist2 = ex * ex + ey * ey;
                        } else {
                            // Distance to the segment, not the line: a spur that runs back along
                            // its own path is a feature, not noise.
                            double t = Math.max(0, Math.min(1, (ex * dx + ey * dy) / len2));
                            double qx = ex - t * dx, qy = ey - t * dy;
                            dist2 = qx * qx + qy * qy;
                        }
                        if (dist2 > worst) {
                            worst = dist2;
                            at = i;
                        }
                    }
                    if (worst > SIMPLIFY_UNITS * SIMPLIFY_UNITS) {
                        keep[at] = true;
                        if (top + 4 > stack.length) stack = java.util.Arrays.copyOf(stack, stack.length * 2);
                        stack[top++] = lo;
                        stack[top++] = at;
                        stack[top++] = at;
                        stack[top++] = hi;
                    }
                }
                for (int i = 0; i < n; i++) {
                    if (keep[i]) {
                        writeLine(px, py, runX[i], runY[i]);
                        px = runX[i];
                        py = runY[i];
                    }
                }
            } else {
                writeLine(px, py, runX[0], runY[0]);
                px = runX[0];
                py = runY[0];
            }
            lastX = px;
            lastY = py;
        }

        private long lastX, lastY;   // the last point actually written

        private void writeLine(long fx, long fy, long nx, long ny) {
            long dx = nx - fx, dy = ny - fy;
            if (dx == 0 && dy == 0) return;
            if (dy == 0) {
                d.append('h');
                number(d, dx);
            } else if (dx == 0) {
                d.append('v');
                number(d, dy);
            } else {
                d.append('l');
                number(d, dx);
                d.append(' ');
                number(d, dy);
            }
        }

        void arcTo(long r, boolean large, boolean sweep, long nx, long ny) {
            flush();
            d.append('a');
            number(d, r);
            d.append(' ');
            number(d, r);
            d.append(" 0 ").append(large ? '1' : '0').append(' ').append(sweep ? '1' : '0').append(' ');
            number(d, nx - x);
            d.append(' ');
            number(d, ny - y);
            set(nx, ny);
        }

        void quadTo(long cx, long cy, long nx, long ny) {
            flush();
            d.append('q');
            pair(cx, cy);
            d.append(' ');
            pair(nx, ny);
            set(nx, ny);
        }

        void cubicTo(long c1x, long c1y, long c2x, long c2y, long nx, long ny) {
            flush();
            d.append('c');
            pair(c1x, c1y);
            d.append(' ');
            pair(c2x, c2y);
            d.append(' ');
            pair(nx, ny);
            set(nx, ny);
        }

        /** Close the subpath. Every caller moves before drawing again, so no point is kept. */
        void close() {
            flush();
            d.append('z');
            placed = false;
        }

        private void pair(long px, long py) {
            number(d, px - x);
            d.append(' ');
            number(d, py - y);
        }

        private void set(long nx, long ny) {
            x = nx;
            y = ny;
            lastX = nx;
            lastY = ny;
            placed = true;
        }
    }
}
