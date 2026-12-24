package com.deltaproto.deltagerber;

import com.deltaproto.deltagerber.model.gerber.GerberDocument;
import com.deltaproto.deltagerber.model.gerber.operation.Arc;
import com.deltaproto.deltagerber.model.gerber.operation.Contour;
import com.deltaproto.deltagerber.model.gerber.operation.Region;
import com.deltaproto.deltagerber.parser.GerberParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * In single-quadrant mode (G74) I and J are unsigned: the file gives the distances to the centre
 * and leaves the side to be worked out from the arc being at most a quarter turn. Read as signed
 * offsets — the multi-quadrant meaning — the centre lands on the wrong side of about every other
 * arc, and a PADS plane with rounded antipads was drawn with a disc over each corner.
 */
public class SingleQuadrantArcTest {

    private static final String HEADER = "%FSLAX24Y24*%\n%MOMM*%\n%ADD10C,0.1*%\nD10*\n";

    private static Arc arc(String body) {
        GerberDocument doc = new GerberParser().parse(HEADER + body + "M02*\n");
        return (Arc) doc.getObjects().get(0);
    }

    /** A counter-clockwise quarter turn about the origin, in each quadrant: the centre is the origin. */
    @Test
    void centreIsFoundInEveryQuadrant() {
        String[] quarters = {
            "X100000Y0D02*\nG74*\nG03X0Y100000I100000J0D01*\n",
            "X0Y100000D02*\nG74*\nG03X-100000Y0I0J100000D01*\n",
            "X-100000Y0D02*\nG74*\nG03X0Y-100000I100000J0D01*\n",
            "X0Y-100000D02*\nG74*\nG03X100000Y0I0J100000D01*\n",
        };
        for (String q : quarters) {
            Arc a = arc(q);
            assertEquals(0, a.getCenterX(), 1e-9, q);
            assertEquals(0, a.getCenterY(), 1e-9, q);
            assertFalse(a.isClockwise());
        }
    }

    /** The same ends drawn clockwise are a quarter turn about the opposite corner. */
    @Test
    void directionPicksTheSide() {
        Arc a = arc("X100000Y0D02*\nG74*\nG02X0Y100000I0J100000D01*\n");
        assertEquals(10, a.getCenterX(), 1e-9);
        assertEquals(10, a.getCenterY(), 1e-9);
    }

    /** Multi-quadrant mode is untouched: the offsets are signed and say where the centre is. */
    @Test
    void multiQuadrantOffsetsStaySigned() {
        Arc a = arc("X100000Y0D02*\nG75*\nG03X0Y100000I-100000J0D01*\n");
        assertEquals(0, a.getCenterX(), 1e-9);
        assertEquals(0, a.getCenterY(), 1e-9);
    }

    @Test
    void regionContoursAreResolvedToo() {
        GerberDocument doc = new GerberParser().parse(HEADER
            + "G74*\nG36*\nX100000Y0D02*\nG03X0Y100000I100000J0D01*\nG01X0Y0D01*\nX100000Y0D01*\nG37*\nM02*\n");
        Contour c = ((Region) doc.getObjects().get(0)).getContours().get(0);
        Contour.ContourSegment s = c.getSegments().get(0);
        assertTrue(s.isArc());
        assertEquals(0, s.getCenterX(), 1e-9);
        assertEquals(0, s.getCenterY(), 1e-9);
    }
}
