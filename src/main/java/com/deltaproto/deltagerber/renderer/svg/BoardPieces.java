package com.deltaproto.deltagerber.renderer.svg;

import com.deltaproto.deltagerber.model.gerber.GerberDocument;
import com.deltaproto.deltagerber.model.gerber.Polarity;
import com.deltaproto.deltagerber.model.gerber.operation.Flash;
import com.deltaproto.deltagerber.model.gerber.operation.GraphicsObject;

import java.awt.Shape;
import java.awt.geom.FlatteningPathIterator;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the pieces of a resolved outline that are the board, and drops a stack-up table, title
 * block or drill legend drawn beside it.
 *
 * <p>Those drawings are closed shapes, so they resolve into material like any board piece: an
 * Altium profile layer with a "Board Layer Stack" table under a round board renders the table as
 * a second piece of green PCB, and a set without a profile derives an island from a title block
 * drawn in the soldermask. What tells them apart is the copper: a board carries <b>flashed</b>
 * copper — pads and vias — and a table carries text and rules, which are draws. So each island
 * (an outer loop with its holes) is scored by the copper flash centres inside it, and the board is
 * the best-scoring island together with every other island holding at least
 * {@link #PANEL_PIECE_FRACTION} of that — the further boards of a panel, which keep rendering. A
 * hole travels with its island. An edge derived from the copper is held to less: a board without a
 * pour derives as fragments, so there only an island with no flash at all is dropped.
 *
 * <p>A piece is not always one island. Java2D's {@code Area} is free to hand one connected region
 * back as several subpaths that meet along a seam, and for a board with large cut-outs it does: a
 * 346 x 500 mm backplane arrived as six bands, the four beside its central window held few pads
 * next to the connector fields above and below, and were dropped as tables — a strip cut out of
 * the board from edge to edge. Islands that share a stretch of boundary are therefore one
 * <em>piece</em>, scored, counted and kept together.
 *
 * <p>Without a flash in any island there is nothing to tell them apart; picking the biggest would
 * be a guess, so nothing is dropped and the guess is only reported.
 */
final class BoardPieces {

    /** An island holding this share of the best island's flashes is another board of a panel. */
    static final double PANEL_PIECE_FRACTION = 0.2;

    /**
     * Islands smaller than this share of the largest are not counted as islands: a closed glyph or
     * a speck left over from the silhouette is not a piece anyone would call a second board. They
     * are still kept or dropped by their copper like any other island.
     */
    static final double MIN_ISLAND_AREA_FRACTION = 0.002;

    /** Flash centres sampled per set; whether an island holds copper needs no more than this. */
    private static final int MAX_FLASHES = 20_000;

    private static final double FLATNESS_MM = 0.02;

    private BoardPieces() {
    }

    /** Centres of the dark copper flashes in {@code coppers}, subsampled to a bounded count. */
    static List<double[]> flashCentres(List<GerberDocument> coppers) {
        List<double[]> all = new ArrayList<>();
        for (GerberDocument doc : coppers) {
            if (doc == null) continue;
            for (GraphicsObject obj : doc.getObjects()) {
                if (obj instanceof Flash f && obj.getPolarity() != Polarity.CLEAR) {
                    all.add(new double[]{f.getX(), f.getY()});
                }
            }
        }
        if (all.size() <= MAX_FLASHES) return all;
        List<double[]> sample = new ArrayList<>(MAX_FLASHES);
        double step = (double) all.size() / MAX_FLASHES;
        for (double i = 0; i < all.size(); i += step) sample.add(all.get((int) i));
        return sample;
    }

    /** One closed subpath: its curves as drawn, and a flattened copy to measure. */
    private record Ring(Path2D.Double path, Path2D.Double flat, double area, Rectangle2D box,
                        List<double[]> probes, List<double[]> points) {
    }

    /** Two boundary edges closer than this (mm) lie on the same line. */
    private static final double SEAM_TOLERANCE_MM = 1e-4;

    /** Shortest stretch (mm) two islands must share to be one piece; a touching corner is not one. */
    private static final double SEAM_MIN_LENGTH_MM = 0.01;

    /**
     * {@code outline} restricted to the board's pieces, carrying what was found. Returns it with
     * only the counts filled in when nothing is dropped.
     */
    static BoardOutline select(BoardOutline outline, List<double[]> flashes) {
        if (outline.isEmpty()) return outline;
        Shape shape = outline.toShape();
        if (shape == null) return outline;

        List<Ring> rings = rings(shape);
        if (rings.isEmpty()) return outline;

        // Depth: how many bigger rings contain each ring. Even depth is an island's outer edge,
        // odd depth a hole in the innermost island around it.
        int n = rings.size();
        int[] depth = new int[n];
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = -1;
            double parentArea = Double.MAX_VALUE;
            for (int j = 0; j < n; j++) {
                if (i == j || rings.get(j).area() <= rings.get(i).area()) continue;
                if (!encloses(rings.get(j), rings.get(i))) continue;
                depth[i]++;
                if (rings.get(j).area() < parentArea) {
                    parentArea = rings.get(j).area();
                    parent[i] = j;
                }
            }
        }

        List<Integer> islands = new ArrayList<>();
        double largest = 0;
        for (int i = 0; i < n; i++) {
            if (depth[i] % 2 == 0) {
                islands.add(i);
                largest = Math.max(largest, rings.get(i).area());
            }
        }

        // Islands that share a seam are one piece: piece[i] is the island that stands for it.
        int[] piece = new int[n];
        for (int i = 0; i < n; i++) piece[i] = i;
        for (int a = 0; a < islands.size(); a++) {
            for (int b = a + 1; b < islands.size(); b++) {
                int i = islands.get(a), j = islands.get(b);
                if (find(piece, i) != find(piece, j) && sharesSeam(rings.get(i), rings.get(j))) {
                    piece[find(piece, j)] = find(piece, i);
                }
            }
        }
        double[] pieceArea = new double[n];
        largest = 0;
        for (int i : islands) {
            int p = find(piece, i);
            pieceArea[p] += rings.get(i).area();
            largest = Math.max(largest, pieceArea[p]);
        }
        int counted = 0;
        for (int i : islands) {
            if (find(piece, i) == i && pieceArea[i] >= MIN_ISLAND_AREA_FRACTION * largest) counted++;
        }

        // Score: flash centres inside the island and outside its holes, pooled over the piece.
        int[] islandScore = new int[n];
        for (int i : islands) {
            Ring outer = rings.get(i);
            for (double[] p : flashes) {
                if (!outer.box().contains(p[0], p[1]) || !outer.flat().contains(p[0], p[1])) continue;
                boolean inHole = false;
                for (int h = 0; h < n && !inHole; h++) {
                    inHole = parent[h] == i && depth[h] % 2 == 1
                            && rings.get(h).box().contains(p[0], p[1])
                            && rings.get(h).flat().contains(p[0], p[1]);
                }
                if (!inHole) islandScore[i]++;
            }
        }
        int[] score = new int[n];
        int best = 0;
        for (int i : islands) {
            int p = find(piece, i);
            score[p] += islandScore[i];
            best = Math.max(best, score[p]);
        }

        if (best == 0) {
            // Nothing to tell the islands apart: keep everything, and say so when it mattered.
            return outline.withSelection(counted, counted, counted > 1);
        }

        // A profile layer's pieces are deliberate drawings, so a piece with a fraction of the
        // board's pads is a table that happens to cover one. A derived silhouette breaks a board
        // without a pour into fragments — a connector's pads apart from the rest — so there only
        // a piece with no pad at all is not board.
        double bar = outline.isFromProfileLayer() ? Math.max(1, PANEL_PIECE_FRACTION * best) : 1;
        boolean[] keep = new boolean[n];
        int kept = 0;
        for (int i : islands) {
            int p = find(piece, i);
            if (score[p] >= bar) {
                keep[i] = true;
                if (p == i && pieceArea[p] >= MIN_ISLAND_AREA_FRACTION * largest) kept++;
            }
        }
        boolean dropped = false;
        for (int i = 0; i < n; i++) {
            if (depth[i] % 2 == 1) keep[i] = parent[i] >= 0 && keep[parent[i]];
            dropped |= !keep[i];
        }
        if (!dropped) return outline.withSelection(counted, kept, false);

        Path2D.Double out = new Path2D.Double(Path2D.WIND_NON_ZERO);
        for (int i = 0; i < n; i++) {
            if (keep[i]) out.append(rings.get(i).path(), false);
        }
        return new BoardOutline(OutlineResolver.toSvgPath(out), outline.isFromProfileLayer())
                .withSelection(counted, kept, false);
    }

    /** Split a shape into its closed subpaths, keeping curves as they are. */
    private static List<Ring> rings(Shape shape) {
        List<Path2D.Double> paths = new ArrayList<>();
        Path2D.Double cur = null;
        double[] c = new double[6];
        for (PathIterator it = shape.getPathIterator(null); !it.isDone(); it.next()) {
            switch (it.currentSegment(c)) {
                case PathIterator.SEG_MOVETO -> {
                    cur = new Path2D.Double(Path2D.WIND_NON_ZERO);
                    paths.add(cur);
                    cur.moveTo(c[0], c[1]);
                }
                case PathIterator.SEG_LINETO -> { if (cur != null) cur.lineTo(c[0], c[1]); }
                case PathIterator.SEG_QUADTO -> { if (cur != null) cur.quadTo(c[0], c[1], c[2], c[3]); }
                case PathIterator.SEG_CUBICTO -> {
                    if (cur != null) cur.curveTo(c[0], c[1], c[2], c[3], c[4], c[5]);
                }
                case PathIterator.SEG_CLOSE -> { if (cur != null) cur.closePath(); }
                default -> { }
            }
        }
        List<Ring> rings = new ArrayList<>();
        for (Path2D.Double p : paths) {
            Path2D.Double flat = new Path2D.Double(Path2D.WIND_NON_ZERO);
            List<double[]> pts = new ArrayList<>();
            for (PathIterator it = new FlatteningPathIterator(p.getPathIterator(null), FLATNESS_MM);
                 !it.isDone(); it.next()) {
                int seg = it.currentSegment(c);
                if (seg == PathIterator.SEG_MOVETO) flat.moveTo(c[0], c[1]);
                else if (seg == PathIterator.SEG_LINETO) flat.lineTo(c[0], c[1]);
                else if (seg == PathIterator.SEG_CLOSE) flat.closePath();
                if (seg != PathIterator.SEG_CLOSE) pts.add(new double[]{c[0], c[1]});
            }
            if (pts.size() < 3) continue;
            flat.closePath();
            double area = 0;
            for (int i = 0; i < pts.size(); i++) {
                double[] a = pts.get(i), b = pts.get((i + 1) % pts.size());
                area += a[0] * b[1] - b[0] * a[1];
            }
            area = Math.abs(area) / 2;
            if (area <= 0) continue;
            // A handful of the ring's own vertices, spread along it, to vote on containment.
            List<double[]> probes = new ArrayList<>();
            int step = Math.max(1, pts.size() / 7);
            for (int i = 0; i < pts.size() && probes.size() < 7; i += step) probes.add(pts.get(i));
            rings.add(new Ring(p, flat, area, flat.getBounds2D(), probes, pts));
        }
        return rings;
    }

    private static int find(int[] piece, int i) {
        while (piece[i] != i) i = piece[i] = piece[piece[i]];
        return i;
    }

    /**
     * Whether two islands meet along a stretch of boundary — the seam {@code Area} leaves when it
     * hands one region back in parts. The two sides run through the same points but need not be
     * cut into the same edges, so what is looked for is a pair of straight edges on one line that
     * overlap; curves are never a seam, and two islands that only touch at a corner share nothing.
     */
    private static boolean sharesSeam(Ring a, Ring b) {
        double tol = SEAM_TOLERANCE_MM;
        double minX = Math.max(a.box().getMinX(), b.box().getMinX()) - tol;
        double maxX = Math.min(a.box().getMaxX(), b.box().getMaxX()) + tol;
        double minY = Math.max(a.box().getMinY(), b.box().getMinY()) - tol;
        double maxY = Math.min(a.box().getMaxY(), b.box().getMaxY()) + tol;
        if (minX > maxX || minY > maxY) return false;
        List<double[]> ea = edgesWithin(a, minX, minY, maxX, maxY);
        if (ea.isEmpty()) return false;
        List<double[]> eb = edgesWithin(b, minX, minY, maxX, maxY);
        for (double[] e : ea) {
            double dx = e[2] - e[0], dy = e[3] - e[1];
            double len = Math.hypot(dx, dy);
            if (len < SEAM_MIN_LENGTH_MM) continue;
            dx /= len;
            dy /= len;
            for (double[] f : eb) {
                // Both ends of f on e's line, then the overlap of the two along it.
                if (Math.abs((f[0] - e[0]) * dy - (f[1] - e[1]) * dx) > tol
                        || Math.abs((f[2] - e[0]) * dy - (f[3] - e[1]) * dx) > tol) {
                    continue;
                }
                double t0 = (f[0] - e[0]) * dx + (f[1] - e[1]) * dy;
                double t1 = (f[2] - e[0]) * dx + (f[3] - e[1]) * dy;
                double overlap = Math.min(len, Math.max(t0, t1)) - Math.max(0, Math.min(t0, t1));
                if (overlap >= SEAM_MIN_LENGTH_MM) return true;
            }
        }
        return false;
    }

    /** The ring's edges, as {@code [x0, y0, x1, y1]}, that reach into the given box. */
    private static List<double[]> edgesWithin(Ring ring, double minX, double minY,
                                              double maxX, double maxY) {
        List<double[]> out = new ArrayList<>();
        List<double[]> pts = ring.points();
        for (int i = 0; i < pts.size(); i++) {
            double[] p = pts.get(i), q = pts.get((i + 1) % pts.size());
            if (Math.min(p[0], q[0]) > maxX || Math.max(p[0], q[0]) < minX
                    || Math.min(p[1], q[1]) > maxY || Math.max(p[1], q[1]) < minY) {
                continue;
            }
            out.add(new double[]{p[0], p[1], q[0], q[1]});
        }
        return out;
    }

    /**
     * Whether {@code outer} contains {@code inner}, by a vote of {@code inner}'s vertices: rings
     * from one resolved outline never cross, but they share coordinates often enough that any
     * single vertex can land on the other's boundary.
     */
    private static boolean encloses(Ring outer, Ring inner) {
        if (!outer.box().contains(inner.box().getCenterX(), inner.box().getCenterY())
                && !outer.box().intersects(inner.box())) {
            return false;
        }
        int in = 0;
        for (double[] p : inner.probes()) {
            if (outer.flat().contains(p[0], p[1])) in++;
        }
        return in * 2 > inner.probes().size();
    }
}
