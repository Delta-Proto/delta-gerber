package com.deltaproto.deltagerber.web;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The board is drawn first and analysed afterwards: the page asks for the drawing with
 * {@code analysis=later} and for the rest with {@code analysis=only}, both in a last line of the
 * request body, so a host that only forwards the body to {@code renderToJson(body)} serves both.
 */
class DeferredAnalysisTest {

    private static final String[] BOARD = {
        "arduino-uno.gko", "arduino-uno.cmp", "arduino-uno.sol", "arduino-uno.stc", "arduino-uno.drd"};

    private static byte[] request(String... names) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (String name : names) {
            byte[] content = Files.readAllBytes(Path.of("testdata/arduino-uno", name));
            String type = name.endsWith(".drd") ? "drill" : "gerber";
            body.writeBytes(("FILE\t" + name + "\t" + type + "\tAUTO\t" + content.length + "\t\n")
                .getBytes(StandardCharsets.UTF_8));
            body.writeBytes(content);
            body.write('\n');
        }
        return body.toByteArray();
    }

    private static byte[] with(byte[] body, String options) {
        byte[] line = ("OPTIONS\t" + options + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] out = Arrays.copyOf(body, body.length + line.length);
        System.arraycopy(line, 0, out, body.length, line.length);
        return out;
    }

    /** Drawing first and analysing afterwards gives, between them, what one request gives. */
    @Test
    void analysisCanFollowTheDrawing() throws Exception {
        byte[] body = request(BOARD);
        String whole = GerberViewerServer.renderToJson(body);
        String drawing = GerberViewerServer.renderToJson(body, false);
        String analysis = GerberViewerServer.analysisToJson(body);
        assertFalse(drawing.contains("\"pcbInfo\""), "absent, not null: that is how the page knows to ask");
        assertTrue(analysis.startsWith("{\"pcbInfo\":{"));
        assertEquals(whole, drawing.substring(0, drawing.length() - 1) + "," + analysis.substring(1));
    }

    /** A host that only knows renderToJson(body) serves whatever the page asked for in the body. */
    @Test
    void theBodySaysWhatIsWanted() throws Exception {
        byte[] body = request(BOARD);
        assertEquals(GerberViewerServer.renderToJson(body, false),
            GerberViewerServer.renderToJson(with(body, "analysis=later")));
        assertEquals(GerberViewerServer.analysisToJson(body),
            GerberViewerServer.renderToJson(with(body, "analysis=only")));
    }

    /** A body without the line — every client there was before it — is answered in one piece. */
    @Test
    void aBodyWithoutOptionsIsAnsweredWhole() throws Exception {
        byte[] body = request(BOARD);
        String json = GerberViewerServer.renderToJson(body);
        assertTrue(json.contains("\"svg\":\"<svg"));
        assertTrue(json.contains("\"pcbInfo\":{"));
        assertEquals(json, GerberViewerServer.renderToJson(with(body, "something=else")));
    }

    /** The options line is not a file: the other endpoints read the same body and stop at it. */
    @Test
    void theOtherEndpointsIgnoreTheLine() throws Exception {
        byte[] body = request(BOARD);
        // Without the header, which carries the time of writing.
        String plain = GerberViewerServer.exportStep(body, 1.6, "board");
        String withLine = GerberViewerServer.exportStep(with(body, "analysis=later"), 1.6, "board");
        assertNotNull(plain);
        assertEquals(plain.substring(plain.indexOf("DATA;")), withLine.substring(withLine.indexOf("DATA;")));
    }

    @Test
    void thePageAsksForTheAnalysisSeparately() {
        String html = GerberViewerServer.getIndexHtml();
        assertTrue(html.contains("'analysis=later'"));
        assertTrue(html.contains("'analysis=only'"));
    }
}
