package com.deltaproto.deltagerber.spec;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The customer uploads {@link DuplicateSets} was written from: each holds the board twice and was
 * read as a board with twice the layers.
 *
 * <p>Customer designs, so they live in the gitignored {@code excluded/multiset/} directory (one
 * folder per upload, the upload's own folders inside it) and this test skips when they are not
 * there. {@link DuplicateSetsTest} covers the same shapes with synthetic files and always runs.
 */
@EnabledIf("fixtureIsPresent")
class DuplicateSetsRealUploadsTest {

    private static final Path FIXTURES = Paths.get("excluded/multiset");

    static boolean fixtureIsPresent() {
        return Files.isDirectory(FIXTURES);
    }

    @ParameterizedTest(name = "{0}: {1} copper layers, {2} x {3} mm")
    @DisplayName("An upload holding the board twice counts one copy")
    @CsvSource({
            // Gerber/ and GerberX2/ folders, exported with different origins (was 8 layers, 243 x 164 mm)
            "7394a4c6, 4, 54.0, 52.0",
            // one folder, the project exported under two base names (was 4 layers)
            "9070f931, 2, 29.05, 21.95",
            // 'Gerber Files/' and 'Gerber X2 Files/' folders, same origin (was 8 layers)
            "b1941cbd, 4, 96.5, 30.0",
            // one folder, only the copper exported twice under two X2 naming schemes (was 12 layers)
            "d459c443, 6, 45.0, 56.0",
            // one folder, an RS-274X set beside an X2 set (was 12 layers)
            "f772a5ac, 6, 40.0, 122.0",
    })
    void countsOneCopy(String upload, int copperLayers, double sizeX, double sizeY) throws IOException {
        Path dir = FIXTURES.resolve(upload);
        List<PcbFile> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path path : (Iterable<Path>) walk.filter(Files::isRegularFile).sorted()::iterator) {
                files.add(PcbFile.of(dir.relativize(path).toString(), Files.readAllBytes(path)));
            }
        }

        BoardSpecification spec = new PcbAnalyzer().analyze(files, AnalysisDepth.SPECIFICATION);

        assertEquals(2, spec.getSetCount());
        assertEquals(copperLayers, spec.getCopperLayerCount());
        assertEquals(sizeX, spec.getSizeXMm(), 0.01);
        assertEquals(sizeY, spec.getSizeYMm(), 0.01);
        // Re-derived from the per-file results alone, as a caller that stored them would.
        assertEquals(copperLayers, BoardSpecification.from(spec.getLayers()).getCopperLayerCount());
    }
}
