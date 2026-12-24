# CLAUDE.md

## Project

Delta Gerber — Java Gerber/NC drill file parser with SVG export.

## Build & Test

```bash
mvn clean test                # Run all tests
mvn test -Dtest=ClassName     # Run a specific test class
```

## Deploy

See [DEPLOY.md](DEPLOY.md) for release instructions. The GPG passphrase is in `.mvn-gpg-passphrase`.

```bash
mvn clean deploy -Prelease -Dgpg.passphrase=$(cat .mvn-gpg-passphrase)
```

## Test data

Customer board files must **not** be committed — this repo is public and published to Maven
Central. Put them under `excluded/` (gitignored) and have the test skip when they are absent
(see `NdcBoardSpecificationTest`), backed by a synthetic fixture that always runs.

## Key Conventions

- Coordinates and dimensions are normalized to millimetres at parse time by **all three** parsers:
  `ExcellonParser` (drill hits, slots, tool diameters), `GerberParser` (operation coordinates,
  aperture sizes), and `Ipc356Parser` (netlist test points, conductors, hole diameters — from the
  file's `CUST` 0.0001 inch or `SI` 0.001 mm grid). The file's native unit (inch/mm) is consumed
  during parsing; on a Gerber or drill document it survives only as `getSourceUnit()`, because the
  format a file declares means nothing without the unit its digits are in (see *Coordinate
  format*).
- After parsing, `getUnit()` returns `Unit.MM` on `DrillDocument`, `GerberDocument`, and
  `Ipc356Document`, so all parsed geometry can be treated as mm with no conversion — drill holes,
  Gerber flashes, and netlist test points share one coordinate space (this is what lets
  `DrillGerberAlignment` correlate them directly).
- Two bounding boxes, and they mean different things. `getBoundingBox()` is the **inked** extent —
  the path grown by half the aperture. `getPathBoundingBox()` is the **centreline**. A board
  outline measures to the centreline, because that is where the router cuts: a 32 mm board drawn
  with a 0.05 mm aperture inks 32.05 mm but *is* 32 mm. (KiCad's `.gbrjob` reports the inked
  figure, so expect our size to be one aperture-width smaller than what a job file declares.)

## Coordinate format

`model.gerber.FormatSpec` is what a file says about its own numbers: digits before and after the
implied decimal point, which zeros are left out, and the unit those digits are in — the "4:3,
leading zeros suppressed" a fabricator asks for. `GerberDocument.getFormatSpec()` reads it from
`%FS%` plus `%MO%` and is null only when the file carries no `%FS%` at all (its coordinates were
unreadable anyway). `DrillDocument.getFormatSpec()` is **never** null: Excellon requires none of
it, so the format is often the one the parser assumed to read the file (2:4 inch, 3:3 metric), and
`declared()` is the only thing that says so. A coordinate carrying its own decimal point suppresses
nothing — `ZeroSuppression.NONE`.

**Never report the format's own letter.** Gerber's `FSL` *omits* the leading zeros; Excellon's `LZ`
*keeps* them and omits the trailing ones. Same letter, opposite meaning, and a set mixes both.
`ZeroSuppression` names what is missing instead, so the two formats land in one vocabulary.

Two files' worth of judgement decide *whose* format counts. Only the **artwork** — copper, mask,
silkscreen, paste, outline, routing — speaks for the board: KiCad plots its drill map in 4:5 against
4:6 artwork, so counting documentation reports every KiCad set as disagreeing with itself over a
drawing nobody fabricates. A set where nothing was recognised as artwork falls back to every
non-drill file, since the empty shortlist is then the classifier's failure, not the set's shape (one
real set here has 20 files all classified `FAB_DRAWING`). And a drill file that declares no format
*and* drills no hole states nothing at all — Altium writes its NC drill report as a `.Txt` beside
the drill files, the extension makes it look like one, and its "format" would be the parser's bare
defaults disagreeing with the real program.

At set level the question is agreement, not the value. `BoardSpecification.getGerberFormat()` and
`getDrillFormat()` are the format the artwork / the drill files agree on, null when they do not —
`getGerberFormats()` then lists what was actually found, and `AnalyzedLayer.getFormatSpec()` says
which file differs. `isFormatConsistent()` judges the set: digits are compared within the artwork
and within the drill program but never between them, since a drill legitimately states a coarser
grid than the artwork (KiCad writes 4:6 mm Gerbers against a 3:3 mm drill), while a **unit**
mismatch is the one fabricators ask you to fix. Unlike via-in-pad this survives
`BoardSpecification.from(layers)` — the format is a per-file measurement and rides on
`AnalyzedLayer`.

## Drill/Gerber origin mismatch

Altium (and others) let the Gerber and NC-drill exports reference different origins, and nothing in
the drill file records the difference. `align.DrillGerberAlignment` recovers it exactly — every
plated hole is concentric with its copper pad, so the `(pad - hole)` vectors collapse to one
translation — and never approximately: no support, no fix.

**Misalignment is judged by hole-on-pad support, never by bounding boxes.** A displaced drill only
clears the board's bounding box when the shift exceeds the board's own size, so on a large board a
badly-placed drill still overlaps it and a box test sees nothing wrong (issue #5). Boxes are only a
cheap *trigger*: a correctly placed hole is always inside the board, so a drill whose bounds are
**contained** in the Gerber bounds is dismissed with no pad index and no correlation — which is what
keeps a healthy set free. Anything poking outside is then counted properly against the pads. The bar
to actually move a drill is raised for one that still overlaps the board (90% of holes, at least 8)
versus one hanging entirely clear of it (50%, at least 3), and a shift must always seat strictly more
holes than leaving the drill alone would — so an NPTH-only file, which matches no pad at any offset,
is never moved.

A drill *set* goes through `analyzeAll`/`alignedAll`, not one file at a time, and **the set agrees on
one origin**. EDA tools split the drill program — Altium writes round holes and slots separately —
and a slot-only file carries no hole centres to correlate, so it can never recover its own offset.
All files in one export share an origin, so the best-supported offset becomes the set's answer and
every other misplaced file takes it, provided the shift lands it on the board.

That covers the file that found *nothing* and the file that found something *else*. A non-plated
file is the usual second case: its holes are not concentric with copper pads at all, so pad support
is noise for it, and a handful of coincidental matches can beat the truth on its own evidence
(issue #13 — an NPTH file resolved an origin 12 mm from its plated sibling's, which matched 2022 of
2034 holes; the misplaced mounting hole then showed up as a mask-opened pad with no hole in it).
Support is the only thing that can rank two answers, so the better-supported one wins outright.
`Result.isInherited()` says an offset came from a sibling, either way.

## Board finish colors

`MultiLayerSVGRenderer.renderRealistic` (and every PNG path built on it) colors the board from
two palettes: `SoldermaskColor` and `SilkscreenColor`. Both are held **per side**, so
`setSoldermaskColor(Side.BOTTOM, BLACK)` recolors only the bottom; the no-`Side` overloads set both.

`NONE` in either palette means *the board was ordered without that finish* — the mask sheet or the
legend group is simply not emitted, rather than drawn in a substitute color. Consequently
`getMaskColor()`/`getColor()` return `null` for `NONE`, which is what the renderer keys off.

Silkscreen is tri-state (unset / a color / none) so the two setters **commute**: unset takes the
color the mask pairs with (white on everything but a white mask, which pairs black), and once a
caller names a `SilkscreenColor` a later `setSoldermaskColor` re-pairs nothing. Don't collapse this
back to "mask setter also assigns silk" — call order would then decide the legend color.

## Browser-optimised realistic view

`MultiLayerSVGRenderer.setBrowserOptimized(true)` writes the realistic view — and the layer view,
below — the way a browser draws cheaply; the picture is the same. It is **opt-in** on the renderer and **on** in
`GerberViewerServer.renderRealisticSide`, and the PNG methods always rasterise the default output
(Batik gains nothing from it). The default output is one element per Gerber object under three
nested luminance masks; a browser pays per element (DOM node, style, paint record) and per mask (an
offscreen buffer the size of the board, on every repaint). Measured in headless Chrome on ten real
renders: 100× fewer nodes, load 4–9× cheaper, a zoom step 2–3× cheaper.

- **`PathMerger`** writes a run of same-coloured objects as a few `<path>`s: everything filled in
  one non-zero path, round strokes in one path per width. One fill path means **one orientation** —
  shapes counter-clockwise, holes clockwise, or overlapping subpaths cancel — so a mirrored flash
  and a clockwise region are reversed on the way out. Paths are **bucketed on a grid**: a single
  path per layer would be culled as one object, and the browser would walk the whole board for
  every tile. Straight runs are thinned to 1.5 µm (Douglas–Peucker); one Altium legend here is
  758 000 segments with a median length of 10 µm.
- **`BoardClip`** is the board edge *and* the drill program as one geometric `clipPath` (still
  `id="board-outline"`), replacing `mech-mask`. A hole wholly inside the board and touching no other
  is just one more subpath wound against the material; only edge-straddling holes, overlapping
  holes and slots are subtracted with `Area`.
- **The soldermask is painted over, not cut out.** Mask and legend go down whole; the openings are
  then painted back — laminate, then copper in the finish colour — through a second geometric clip
  (`sm-top-open`). The finish pass draws only the copper objects whose bounds meet an opening.
  Painting back needs the openings as *geometry*, so a mask file's clear objects are resolved by
  `PolarityMaskHelper.inkedPath`.
- **Clears are geometry where affordable** (`PolarityMaskHelper.renderResolved`): a masked set is
  cut cell by cell with `Area`, and keeps its mask only above 1.5 MB of path data per cell.

It falls back to the default output — same bytes — for what it cannot say exactly: more than one
soldermask layer or copper from both sides in one render, `flipY(false)`, polygonised output. A
clip path must stay a **single `<path>`** or Chrome rasterises it as a mask again. Don't compare the
two outputs pixel for pixel at low resolution: the default output accumulates antialiasing where a
file draws a line three times, and shows seams inside a pad EAGLE painted with a 0.1 mm brush; the
merged path has neither. `BrowserOptimizedRealisticTest` compares block-averaged rasters instead.

**The layer view is merged the same way** (`render` under the same setting, on in
`GerberViewerServer`): each layer keeps its `<g class="layer">` — id, colour, `display`, opacity,
which is everything the viewer touches — and holds `emitMerged`'s paths instead of one element per
object; drill hits are circles in one fill path per grid cell, all wound one way so a nibbled slot
adds up, and slots one round-capped stroke path per tool. Layer numbering, and so every mask and
aperture id, is the default output's. Measured in Chrome on eight real sets: merging alone took the
two worst from 4 and 6 frames a second while zooming to 60 and 40 (60 and 55 on its own layer, below),
the response is about half the size, and the page has the board up 2–6× sooner. `flipY(false)` and polygonised output get the default writer; `renderInverse` always does.
`BrowserOptimizedLayerViewTest` compares the rasters.

**A region whose contours overlap is a path of its own, `fill-rule="evenodd"`** — which is what the
default output writes — and is never resolved through `Area` except for a caller that needs one
non-zero path (`fillPath`: a clip, a boolean). `Area` returns such a region as scanline slivers: one
PADS plane of 46 contours, 0.9 MB in the file, came back as 680 000 subpaths and 31 MB of path data.

**The two writers are not interchangeable on a macro with an exposure-off primitive.** The default
output paints the "off" primitive in the clear colour, which in the layer view is the layer's own —
so a donut macro (a disc, then a smaller disc with exposure 0) is a solid disc there. The merged
output takes `MacroAperture.getShape()`, which subtracts it, and draws the ring. The merged picture
is the right one; don't "fix" a comparison between them by making it solid again.

**Single-quadrant arcs (G74) carry unsigned I/J**, and `GerberParser.arcCenter` picks the centre
from the four sign combinations: the one that puts both ends on one circle with at most a quarter
turn in the direction drawn. The flag used to be parsed and ignored, so the offsets were read as
signed and about every other arc got its centre on the wrong side — a PADS plane (inch 2:4, G74)
had 715 of 1 395 contour arcs sweeping more than 180°, drawn as a disc over each rounded antipad,
and every measurement on that copper was of the wrong shape. `SingleQuadrantArcTest` pins it.

## The viewer draws first and analyses afterwards

On a dense board the DFM checks take several times longer than the drawing, so the page asks for
them separately: a last line in the request body, `OPTIONS\tanalysis=later`, gets the render
response without a `pcbInfo` member, and a second request with `analysis=only` gets
`{"pcbInfo": …}` alone, shown in the tab when it arrives. **The option travels in the body, not the
query**, so a host that only forwards the body to `GerberViewerServer.renderToJson(body)` — dp-3 does
— serves both halves without knowing about either; a library that predates the line stops reading at
it and answers whole, which the page also accepts (`'pcbInfo' in data`). The set is parsed twice,
deliberately: the two requests share nothing but the body, because a host may answer each from a
different sandboxed process. `renderToJson(body, analyse)` and `analysisToJson(body)` are the same
choice for a caller that makes it itself; `DeferredAnalysisTest` pins that the two halves add up to
the one-request answer byte for byte. The bundled server runs four threads so an analysis in flight
does not hold up the next render.

**The zoom is split between layout and transform, and that is what keeps it sharp.** The drawing
sits on a layer of its own (`will-change: transform` on `#svg-content`, permanently), which the
browser moves and scales without drawing the board again. Such a layer is rasterised at the size it
is *laid out* at and only stretched by its transform, so the page lays the SVG out at `rasterScale`
(its `width`/`height`) and gives the transform the leftover, `scale / rasterScale`. A pan redraws
nothing. A zoom redraws once the leftover passes 12% of enlargement — but each redraw is timed and
the next waits four times as long, so a board that takes 70 ms to draw is redrawn a few times a
second and is slightly soft *while it moves*, never more than 2× — and exactly, 120 ms after the last
change. Don't go back to putting the whole zoom in the transform under the hint (the first version:
every zoom was a blurry enlargement until it stopped), and don't drop the hint (the two densest
boards then zoom at 40 frames a second). At rest the layer is placed on whole device pixels; at a
fractional offset the compositor resamples it and every edge softens by half a pixel.

Both halves are there for Safari as much as for Chrome. WebKit never redraws a composited layer for
its transform scale (bug 27684, open since 2009), so there the layout size is the *only* thing that
sets the resolution; and it draws an SVG mask into a clamped bitmap (bugs 110357, 255734), which is
why the stencil is a path (see *Paste and stencil*). The mask blur reproduces in Playwright's
WebKit; the layer blur does not, because its screenshots are repainted rather than composited.

**Switching views keeps the place.** The layer view and the two board views have different
viewBoxes and the bottom is mirrored, so the page remembers the board point in the middle of the
canvas (mm, Gerber frame) and the scale — `place`, updated on every move — and `keepPlace()` turns
it into a pan for the view being shown. Turning the board over keeps the same point centred, so the
picture mirrors about the middle of the canvas, not the middle of the board. A new set clears it.

## Id namespacing (two SVGs in one page)

Ids are unique per HTML page, not per `<svg>`, and `render`/`renderInverse` number aperture defs
`L<n>_ap<dcode>` by input position while `renderRealistic` numbers them by layer role — so a paste
overlay inlined over the realistic board resolved `#L0_ap10` to the board's *copper* aperture.
`MultiLayerSVGRenderer.setIdPrefix(String)` prefixes every id and every `href="#…"` / `url(#…)`
in all three, applied once to the finished document (`namespaceIds`) rather than at each emitter, so
a new id cannot escape it. Unset, the output is byte-identical; set, the per-layer group id in
`render` becomes `<prefix><sanitised file name>`. The thermal macro's clip path is scoped to its
aperture def and primitive index — keyed on the centre alone, every thermal in a document declared
`thermal-clip-0-0` and clipped to the first one's circle. `SvgIdPrefixTest` pins both. The library's
viewer shows one SVG at a time and is unaffected.

## Paste and stencil in the realistic view

`renderRealistic` emits the side's solder paste twice, **hidden**: a `pcb-paste` group drawing the
paste over the finished board, and a `pcb-stencil` group — a square foil `STENCIL_MARGIN_MM` (300 mm)
beyond the board on every side, with the apertures cut out by the same artwork used in black in
`stencil-mask`. Both sit outside the outline clip, because the sheet reaches far past the board, and
both are `display="none"`, so a PNG thumbnail rasterised from the same SVG shows neither. The
viewer's paste row (shown with Board Top / Board Bottom) switches one or the other on, previews it on
hover, and sets its opacity — all client-side, no re-render. Only the side's own paste file goes in
(`filterForSide` and the server's twin filter both pass `PASTE_TOP` to the top render), and a side
without one gets no groups, which is what greys the row out.

In the browser-optimised output the stencil is **one path** — the foil with the apertures cut out
by `PolarityMaskHelper.cutOut` — and there is no `stencil-mask`. A mask the size of the sheet (the
board plus 300 mm a side) is an offscreen buffer the browser makes at whatever resolution it can
afford, and zoomed in the apertures then have no sharp edge. The default output keeps the mask.

## Negative copper images (plane layers)

Altium's plane layers (`.GP1`, `.GP2`) declare `.FilePolarity,Negative` and draw their
**clearances** — the pull-back stroked along the board edge, the antipads, the thermals — so the
copper is everything they leave untouched. `model.gerber.NegativeImage.toPositive(doc, extent)`
rewrites one as the painter's model already says it: a dark region over the board outline, then
every object with its polarity flipped. Nothing downstream — polarity masks, `CopperGeometry`, the
DFM checks — knows about negativity; they see positive copper. The converted document is marked
`isInvertedImage()` and still *declares* negative (the attribute describes the file), which is
what keeps it from being inverted twice and out of the outline's evidence.

**Which layers this applies to is decided by function, not by the attribute.** A solder-mask file
is negative by the same convention — what it draws is the openings — and is already rendered that
way, so only copper is converted. Both pipelines do it: `MultiLayerSVGRenderer.positiveImages`
runs at the top of every render entry point, and `PcbAnalyzer` converts a copper document right
after parsing it. The extent is `resolveBoardOutline`'s, the one place the board edge is decided,
and a negative copper layer is **never evidence for it** (its drawing is clearances; its copper is
the extent itself). A set with no resolvable edge falls back to the plane's own bounding box, which
its pull-back bounds anyway. The analyzer therefore reads planes **last**, after every positive
copper layer, and retains those layers as edge evidence only when the set's headers say a plane is
present (`NegativeImage.headerDeclaresNegative`).

Three consequences the detectors needed: a clear stroke is never a track (`minTrackWidthUm` skips
clears — a plane's 1 mm pull-back is not its narrowest conductor); `CopperGeometry` keeps a clear
stroke whose endpoints sit on the board edge, where it drops a dark one (dropping the pull-back
would put copper back where the file took it away); and `ConductorWidthDetector` reads two clears
within 10 µm as one clearance stated twice — Altium cuts a plane's clearance as a region *and*
strokes its boundary, and the two differ by coordinate rounding, which read as 0.6 µm of copper.

## Layer colours in the layer view

`renderer.svg.LayerPalette.colorOf(LayerType, innerNumber)` is the colour a layer gets when layers
are viewed individually, and it is decided by the layer's **type**, never its file name — the
shipped NUCLEO example is named in words ("top layer.gbr") and used to render in the fallback grey,
with "bottom **sol**der mask" reading as EAGLE's `.sol` bottom copper. The palette is KiCad's
default PCB theme, except that In7/In8 take the Eco1/Eco2 colours so no two layers share one.
The palette is KiCad's and only reads on KiCad's near-black canvas (its silkscreen is 1.0:1 against
a light grey), so the viewer draws the layer view on `#001023`, KiCad's board background, in **both**
themes — `--bg-viewer` in `index.html`, pinned by `LayerPaletteTest`; only the chrome follows the
theme. `GerberViewerServer` assigns the colour after inner-layer normalisation (an inner layer is
coloured by its index) and sends it in the render response; the viewer has no colour table of its own.

## Polarity masks

Gerber is a painter's model: a clear object erases everything drawn before it where it lies.
`renderer.svg.PolarityMaskHelper` renders that with SVG masks, and **masks are scoped, flat, and
sized**: a dark object is masked by exactly the later clear *runs* whose bounding boxes reach it,
objects nothing reaches are emitted bare, and each distinct set of runs is one `<g mask>` whose
mask holds only the clears of those runs within the set's extent, stated as a `userSpaceOnUse`
region. Don't go back to nesting one mask per clear run around everything before it — it is just
as correct and it is what made an Altium legend with 211 polarity flips (inverted labels, then a
run of 1 393 pad knockouts) cost 15 s in Batik, lose the labels to 211 rounds of mask rounding,
and repaint at four frames a second in the browser. Keying by run rather than by clear object is
deliberate: the knockout run then masks the strokes it trims with one mask instead of 1 400
near-identical ones. The region must be explicit because the default is the group's bounding box
in objectBoundingBox units, which excludes stroke width — a group holding one horizontal trace
has a zero-height region and the trace vanishes. Reordering dark objects is free because a layer
is one colour under one group opacity. `PolarityMaskScopingTest` pins the structure on a
synthetic legend; the real one is a customer file and lives under `excluded/`.

## Board outline, and the STEP export

`MultiLayerSVGRenderer.resolveBoardOutline(layers)` is the **one** place the board edge is decided,
and it returns a `renderer.svg.BoardOutline` — the path plus whether it came from a profile layer or
was derived. A profile layer is chained into loops by `extractOutlineLoops` and those loops are
resolved into material by `renderer.svg.OutlineResolver`; a set with no profile gets
`OutlineDeriver`'s copper silhouette instead. Both the realistic view's clip path and
`renderer.step.StepExporter` go through it, so what renders is what gets extruded. Don't re-derive
an outline in a new caller; add a consumer of `BoardOutline`.

**The fill rule is always `nonzero`, and that is not a detail.** Cut-outs used to arrive as extra
loops for an even-odd rule to subtract, which is right only while loops *nest*. Loops that merely
**overlap** cancel under it, and one feature drawn as several overlapping rectangles is routine —
Altium writes an L- or C-shaped routed slot that way, and every overlap came back as board (issue
#13); so does a profile emitted twice, which cancels the board away entirely. `OutlineResolver`
settles the topology geometrically instead — identical loops collapse, loops at even nesting depth
union into material, odd ones subtract — and hands over material already wound so nonzero is the
whole story. Enclosure needs 60% of a loop inside the other, not all of it, because an edge notch is
drawn straddling the outline and is still a cut-out.

**An open chain is a route, not a loop.** A chain that never meets its own start bounds nothing, so
it contributes the width of the aperture that drew it swept along it — a 1 mm slot, not the polygon
you get by joining its ends (which is what turned a C-shaped slot into a filled wedge). The one
exception is a chain spanning most of the layer: that is the board edge with a piece missing, and
closing it is the only reading that yields a board at all.

**A profile layer must enclose a board to be one.** Allegro's `BOARD GEOMETRY/DIMENSION` film can
ship as the outline with nothing on it but the dimension figures ("311.65", "234") stroked beside a
board drawn nowhere in the file; taken as the edge, the realistic view showed only the digits and the
specification measured the text. `OutlineResolver.enclosesBoard` asks whether the layer's own
material covers at least 5% of its own extent — decided from the layer alone, no copper, so
`MultiLayerSVGRenderer.enclosesBoard(doc)` gives the renderer and `PcbAnalyzer` the same verdict. A
layer that fails never wins the edge (it can still lend regions as a loser); with none left the edge
is derived from copper, and the analyzer reclassifies the file `MECHANICAL_DRAWING` "(no board edge)"
so its extent is never the board's size. An outline that draws nothing is left alone, as before.

**A set routinely ships more than one profile layer** — a quarter of the real sets in `excluded/`
carry two or three, because the fabrication guidance itself is split between "put the edge on the
keep-out layer" and "put it on a mechanical layer", so tools emit both. When they do, the edge and
its cut-outs can land on *different* files: Altium writes the panel edge to `.GKO` and the routed
slots to `.GM`, and reading only the first one found is what rendered a panel with no cut-outs.
All of them are considered. The board is the **tightest outer hull** that holds as much copper as
any candidate does — outer hull, not material, because judging on material rewards a layer for
punching holes, and a fab drawing that boxes every component would win on being "tighter" while
riddling the board. From the losers only **regions** are taken, and only where they fall on land the
winner still calls material: a G36 region states an area outright, a closed run of strokes on a
mechanical layer is as likely to be a component box (one set here has 178), and a region landing in
a hole the winner already cut is the same slot said twice — which, left in, reads as an island of
material and fills the slot back in.

**The board is the piece with the pads.** A stack-up table, title block or drill legend drawn as
closed shapes beside the board resolves into a second piece of material — on the profile layer (an
Altium "Board Layer Stack" table under a round board) or in a derived silhouette (a title block drawn
in the soldermask). `resolveBoardOutline` ends in `renderer.svg.BoardPieces.select`: each island (an
outer loop with its holes) is scored by the dark copper **flash** centres inside it — pads and vias;
a table's lettering and rules are draws — and only pieces holding at least 20% of the best score are
kept (every board of a panel), holes travelling with their island. A derived edge only drops pieces
with no flash at all, because a board without a pour derives as fragments. With no flash in any piece
nothing is dropped and `BoardOutline.isSelectedBySizeOnly()` says so; `getIslandCount()`,
`getPieceCount()` and `droppedPieces()` report the rest, and
`MultiLayerSVGRenderer.setBoardPieceSelection(false)` gives the outline as resolved. When pieces were
dropped the raster thumbnail frames to what is left, so the PNG's mm rectangle is the board's.

**A piece is not an island.** Java2D's `Area` hands one connected region back as several subpaths
meeting along a seam (the same thing `StepExporter.weldSeams` undoes), and a board with large
cut-outs arrives as horizontal bands. Scored one by one, the bands beside a 346 x 500 mm backplane's
central window held few pads next to the connector fields above and below and were dropped as
tables — a strip of board missing from edge to edge, and only when copper was present, since
without flashes nothing is dropped. So islands that share a stretch of straight boundary
(`BoardPieces.sharesSeam`; a touching corner is not one) are unioned into one piece, and score, area,
`getIslandCount()` and the keep/drop decision are all per piece. The path itself is left as `Area`
wrote it. `BoardPieceSeamTest` pins it on a hand-written banded path and on the real set.

**A nested loop full of copper is not a cut-out.** Nothing is routed over a hole, so copper inside a
loop means it is a second outline of a board that is already there — the individual board keep-outs
an Altium panel draws inside the panel edge, or the same profile repeated on another mechanical
file. Those stay material. This is the one judgement that needs the copper layers, so a set without
copper falls back to nesting alone, exactly as before.

`StepExporter` extrudes that outline into an ISO 10303-21 (AP214) B-rep: bottom face at z=0, top at
the thickness, one planar wall per polygon edge, X/Y left in the Gerber frame's millimetres so the
solid lines up with everything else the library reports. Everything the set drills (`DrillHoles`,
mirroring what the realistic view's `mech-mask` punches) is subtracted from the outline **before**
the loops are nested — one `Area.subtract` for the whole drill program. It is deliberately *not*
clipped to the board first: a mouse bite is a hole that straddles the routed edge, and subtracting
it unclipped is what scallops the edge. Loop nesting is resolved by **parity** —
a loop enclosed by an even number of others is material and becomes its own `MANIFOLD_SOLID_BREP`,
an odd one is a cut-out in the innermost loop enclosing it — which agrees with the material
`OutlineResolver` hands over and is harmless for a derived silhouette, whose loops never nest.
Enclosure is decided by a *vote* of
the inner loop's vertices, not one representative point: board geometry is grid-aligned and loops
share coordinates constantly, so any single test point lands on the other loop's boundary often
enough to matter, and a crossing test answers arbitrarily there.

Java2D's `Area` is free to hand one connected region back as several subpaths meeting along a
seam, and with a few hundred holes subtracted it does — the board arrives sliced into horizontal
bands, which extrude into separate solids that merely touch. `weldSeams` undoes it: both sides of
a seam traverse the same points (after `splitAtSharedVertices` gives them the same vertices), so
every directed edge with an exact opposite twin is cancelled and the survivors are re-chained. On
a genuine boundary nothing cancels, so it is a no-op where there was no seam.

The two flat faces are named `top`/`bottom` and carry the words as well: `StrokeFont` (a
single-stroke plotter font, hand-built so output stays identical on every host — `java.awt.Font`
would depend on the machine's fontconfig and hand back empty glyphs on a stripped container) draws
them into a `GEOMETRIC_CURVE_SET` in its own `GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION`,
linked by a `SHAPE_REPRESENTATION_RELATIONSHIP`. Annotation, never material: the solid is
byte-identical with the labels off, and the underside's word is mirrored so it reads from below.

Orientation is carried entirely by winding — material loops counter-clockwise seen from +Z,
cut-outs clockwise — which is what lets one wall construction serve both and makes the shell close
(every edge used exactly twice, once in each direction; `StepExporterTest` asserts it). Thickness is
the one number no Gerber file carries: it defaults to `DEFAULT_THICKNESS_MM` (1.6 mm) and every
entry point takes it — the library setter, `GerberViewerServer.exportStep`, the
`POST /api/gerber/step?thickness=` query parameter, and the viewer's thickness box. A set that
ships a `.gbrjob` or IPC-2581 stack-up states a real one in `BoardSpecification.getBoardThicknessMm()`.

## Board analysis

`classify.LayerClassifier` decides what each file in a set is, from strongest evidence to weakest:
X2 `.FileFunction` → Allegro `FILE IDENTIFICATION RECORD` → Excellon `;TYPE=` → filename patterns
ordered by the CAD tool detected from `.GenerationSoftware`. It never mutates its pattern tables.

`LayerClassification.number()` is the stack-up index, and it exists **iff** the layer is inner
copper — the record's constructor drops it otherwise, so no caller has to remember. Outer copper
gets none: its side already says everything, and the `L<p>` an X2 file gives it is just the absolute
stack position. `renderer.svg.LayerType.of(function, side)` is the one place a classification
becomes something a renderer can draw, and `getFunction()`/`getSide()` invert it.

Inner-layer numbering is a **set-level** question. Protel (`.G1`) and Allegro (`IN1`) count inner
layers from 1; Gerber X2 (`Copper,L2,Inr`) states the absolute stack position, so KiCad's `In1_Cu`
arrives as 2. Altium's Protel-extension export numbers signal (`.G<n>`) and **plane** (`.GP<n>`)
layers as two separate series — a six-layer board ships `G1 G2 GP1 GP2`, and reading the digit
would make G1 and GP1 the same layer — so the classifier takes the number from the
`G04 Layer_Physical_Order=<p>*` comment Altium writes on every copper file, which counts like X2's
`L<p>` (issue #9's 6-layer test set reported 4 copper layers before the planes were recognised).
`LayerClassifier.normalizeInnerCopperNumbers(List)` shifts a whole set so its lowest
inner layer is 1 — shifting, not densely renumbering, so a gap stays a gap (a missing file, not a
shorter stack-up). `PcbAnalyzer` applies it to the classifications it derived; a classification
supplied on a `PcbFile` is final and is never renumbered.

`spec.PcbAnalyzer` classifies, measures and reduces a whole set to a `spec.BoardSpecification`
(size, copper layer count, mask/silkscreen/stencil sides, min track in µm, min drill in mm).
It never renders. `BoardSpecification.from(List<AnalyzedLayer>)` re-derives the same answer from
persisted measurements, without the files.

`dfm.ViaInPadDetector` answers one DFM question: is any drilled hole inside a surface-mount pad
(*via in pad*), and if so does that actually force a filled-and-capped via process (IPC-4761
Type VII), which drives cost.
The pad geometry comes from the **solder-paste** layer — paste marks exactly the SMD lands and a
through-hole pad gets none — so a hole whose centre falls in a paste opening is the via in pad; this
catches thermal vias under a QFN/BGA pad and ignores an ordinary plated through-hole. Holes must be
in the Gerber frame first (`detectAligned` runs `DrillGerberAlignment` for a drill on a foreign
origin). `PcbAnalyzer` collects the paste pads, drill holes and copper flashes as it parses (heavy
copper is still released; only its flash centres survive), correlates them once, and surfaces the
verdict on `BoardSpecification.hasViaInPad()` / `getViaInPadCount()` / `getViaInPadSide()`. That
getter is `null` — *not determined* — when the set has no paste or no drill, or was rebuilt from
persisted `AnalyzedLayer` measurements (via-in-pad is a two-layer relationship, so
`BoardSpecification.from(layers)` cannot re-derive it; pass a stored result to
`from(layers, viaInPad)`). Paste is parsed for this even at `SPECIFICATION` depth when a drill is
present, because the verdict *is* part of the specification.

Finding a hole in a pad and *needing to plug it* are two different answers, and the detector keeps
them apart. The hits are grouped by the pad they sit in — one `ViaInPadGroup` per paste opening,
carrying that opening's true area in mm² (the aperture as flashed, or the painted region — not its
bounding box), the hole diameter and how many holes landed there. `ViaInPadPolicy` then reads the
group: **several vias in one pad** is a via field, which only ever appears under a heat spreader, and
**a pad far larger than its holes** carries paste to spare, so what wicks down the barrel does not
starve the joint. Either makes the pad thermal and needs no cap; anything else — the lone via in an
0402 or SOIC land — does. So `hasViaInPad()` is the geometric fact and
`requiresFilledAndCappedVias()` is the process verdict, and a board of QFN thermal vias answers
`TRUE` to the first and `FALSE` to the second. Quote off the second. The default thresholds (2 vias;
25× the hole area with a 2.0 mm² floor) put the cut between a QFN heat pad and a discrete land —
fabricators disagree about exactly where it sits, so every judging method takes a `ViaInPadPolicy`
overload.

**A via is a hole location, and only one that reaches the pad's surface.** On an HDI board the same
x,y arrives from several drill files — a stacked microvia is one hit per drill pair, and Altium writes
every pair both as a Gerber X2 drill layer and as an NC drill file — so hits within
`ViaInPadDetector.SAME_HOLE_MM` (10 µm) are one hole; counting hits made every 0.05 mm² BGA land a
"via field" of four or six and called it thermal (a 12-layer set reported 0 pads needing fill where
~300 did). And a hole wicks solder from a pad only if its drill ends on that pad's outer layer, so a
drill's `model.drill.DrillSpan` decides: a top pad counts spans that include layer 1, a bottom pad
spans that include the bottom layer (the copper count, or the deepest span when that is larger). The
span comes from the X2 `.FileFunction,Plated,i,j,…` (set by `PcbAnalyzer.gerberDrill`) or KiCad's
`; #@! TF.FileFunction` Excellon comment; a plain Excellon file has **none**, and its holes count as
before, flagged by `ViaInPad.isSpanKnown()` — never inferred from the file being "plated", because
Altium's `.TX3` is a buried pair classified `DRILL_PLATED`. An unstated hit coinciding with a stated
one of the same diameter is the same hole exported twice and takes the stated answer.

`ViaInPadSummary` (`BoardSpecification.getViaInPadSummary()`) is the evidence behind the boolean:
pads with a hole, thermal, needing fill, and the fill pads grouped by identical pad with their paste
file and first locations — what lets a reviewer see "1 of 56", or a paste file from another design.
`requiresFilledAndCappedVias()` stays the strict boolean (any non-thermal pad). The answer to quote
off is `getViaInPadVerdict()` (`ViaInPadVerdict`: `NO_FILL`, `REVIEW`, `FILL`), and `FILL` is kept for
what a via-in-pad design actually looks like: an **array of small lands** with a via in each — at least
`ViaInPadPolicy.getMinFillLands()` (4) identical pads of at most `getMaxFillLandAreaMm2()` (0.35 mm², a
⌀0.65 mm ball land), `PadKind.isFillLandArray()`. Any other non-thermal pad — a stray via in a
passive's land, a handful of 0.5–1 mm² pads — is `REVIEW`: in production every detector `FILL` a person
reviewed under the old rule (any fill pad not marginal) was set back to no fill, 7 of 7, and none was a
BGA. `PadKind.isMarginal()` (within 2× of the thermal thresholds) is descriptive and no longer decides
anything. The verdict judges every pad, not just the ones the summary lists, and
`getFillPadsWithUnknownSpan()` says when it rests on holes of unstated span.

`spec.BoardStack` is the board's physical build-up **and** its finished thickness — one value,
because the two come from the same file and a total taken from a different file than the layers is a
bug. Its entries are `spec.StackEntry` rows (dense ordinal, `StackFunction`, name, thickness in
picometres, material, `estimated`), surfaced as `BoardSpecification.getStack()`, with the total on
`getBoardThicknessPm()`/`Mm()`. Four ways to build one: `from(GerberJobDocument)` (a `.gbrjob`'s
`MaterialStackup` plus `GeneralSpecs.BoardThickness`), `from(Ipc2581StackupDocument)`, `of(entries,
thicknessPm)` for persisted rows or a format we do not parse (ODB++ — pass its matrix rows and
`.board_thickness`), and `estimate(layers)` from the classified layers, which is what most sets get.
An estimated stack has the right layers in the right order (legend, paste, mask, copper top → inner
by number → bottom, then out again), no dielectrics and no thickness anywhere.

**Either half can be missing and both cases are real**, so they resolve separately: a file that
states a thickness but no stack-up (EAGLE, ODB++) still answers `getBoardThicknessPm()` while the
layers are estimated; a KiCad 6/7 stack-up states layers with no thicknesses and the total still
comes from `GeneralSpecs`. Where nothing declares a total, it is the sum of the entries that state
one. `PcbAnalyzer` picks up a `.gbrjob` or an IPC-2581 file in the set automatically and prefers
whichever states more.

`parser.Ipc2581StackupParser` reads **only** the stack-up of an IPC-2581 file (`.cvg`/`.xml`) —
`CadHeader/@units`, the `Spec` material names, the `Layer` functions and the `Stackup` — as a StAX
stream that stops at `</Stackup>`, which sits in the first ~2% of the document. These files run to
158 MB and the stack-up is a few kB. It is the only format we read that states a thickness per layer
*and* for the board; an IPC-2581 stack-up group also lists documentation layers (assembly, courtyard,
drill guide) with `thickness="0"`, and `Ipc2581StackupDocument.Function.isPhysical()` is what keeps
them out of the stack.

Thickness is `Long` picometres, never a `double` of mm: 1 mil = 25 400 000 pm and 1 µin = 25 400 pm
exactly, so nominal values in either unit system are integers and a stack of them sums exactly (real
KiCad boards add back up to their declared 1.6 mm). Job files quote mm; the conversion happens once,
in `BoardStack`.

`StackFunction` is a **separate vocabulary** from `classify.LayerFunction` on purpose — the latter is
the role a *file* plays, and a dielectric is not a file. `LayerFunction.isPhysical()` (copper, mask,
silkscreen, paste) is the bridge: does this file occupy a z-position. There is **no CORE or PREPREG**
and the split is never inferred: the job file format has one `Dielectric` type and no field that
separates them, and across a corpus of 29 real `.gbrjob` files not one names either. Which layers a
fabricator builds from core and which from prepreg is the fabricator's call, and it is not in the
files. `OTHER` exists for a type we do not model (a flex coverlay, say) — the entry keeps its place,
name and thickness, so the stack still adds up to the board.

IPC-2581 *does* have `DIELCORE`/`DIELPREG` — and cannot be trusted on it: the Altium exports in the
corpus label every dielectric `DIELCORE`, including the ones whose `Spec` material is `PP-001`. The
raw value stays on `Ipc2581StackupDocument.StackupLayer.rawFunction()` and the material name is
carried through, so a caller who wants to make that call still can.

`spec/JobFileCorpusTest` pins what those 29 real files actually contain: exactly five `Type` values
(Copper, Dielectric, SolderMask, Legend, SolderPaste) and four stack shapes; copper entries always
equal `LayerNumber` with one fewer dielectric; stated thicknesses sum to the declared
`BoardThickness` exactly, on every board. KiCad writes a stack-up from v6 but thicknesses only from
v8; **EAGLE/Fusion writes no stack-up at all** and puts the general specs under `Overall` (with
`Name.ProjectId` the other way round), which `GerberJobParser` reads as a fallback — without it
those files are not even recognised as job files.

`dfm.AnnularRingDetector` answers the other DFM question a fab's capability table asks: how much
copper is left between a drilled hole and the edge of its pad. The ring is the **shortest distance
from the hole's edge to the pad's edge over every direction** — not `(pad − hole) / 2`, which is
only true of a round pad with a centred hole. An obround pad is decided by its short axis and a hole
sitting off-centre by its near side, which is the side that breaks out. It is measured against the
*drilled* diameter, and reported per copper layer (`PadRing`) with the worst of them as the hole's
answer (`AnnularRing`), because a via's ring differs layer to layer and the breakdown is what a
designer fixes. `BoardSpecification.getMinAnnularRingMm()` is the set's tightest;
`AnnularRingPolicy` holds the thresholds (0.15 mm by default, outer and inner alike;
`IPC_6012_CLASS_3` is an *acceptance* limit, not a design rule).

**A pad is a flash or a short stroke that contains the hole's centre — never a region.** A poured
plane swallows every hole that crosses it, so counting it would report an ample ring for a via that
is only passing through; the cost of that choice is a plane-connected via with no flash of its own,
which reports no pad on that layer and takes its ring from the layers that have one. Strokes are in
because EAGLE draws an oblong through-hole pad as a swept aperture — 120 of the Arduino Uno's 285
pads are strokes, and a flashes-only check finds no pad for two thirds of its holes.
`PcbAnalyzer` keeps only flashes and strokes no longer than twice their width (a trace runs tens of
times its width), which is what lets it drop the copper documents and still answer the question.

Copper is read in **file order**, so a clear flash erases what is under it: a via inside an antipad
has *no pad* on that layer rather than a ring of zero — without that, every via through a plane
reads as broken out. Where several objects contain a hole (a pad plus the trace entering it) the
ring is the largest any single one allows: copper is really their union, whose edge is at least as
far away, so the answer errs towards reporting less copper than there is.

Three answers that must not be conflated: a **tight** ring (under the rule), a **breakout** (the
hole's edge crosses the pad's — negative by more than a rounding error; a pad drawn to the size of
its hole is not one), and a **hole with no pad at all**. The last is an NPTH mounting hole or a
buried via whose layers are absent — or a plated hole that lost its pad, which
`getPlatedHolesWithoutPad()` separates. Reporting any of them as ring zero buries the others.

**A non-plated hole is not measured.** It has no barrel to connect, so a ⌀3.2 mm mounting hole
through a plane is exempt rather than a spectacular breakout. Plating rides on `Tool.getPlated()`
(`Boolean`, null = the file did not say), read from Excellon's `;TYPE=PLATED` / `;TYPE=NON_PLATED`
comments — which apply to the tools *after* them, since one Altium file routinely holds both and
switches partway down its tool table — and set from the classification for a file named non-plated. Cadence
Allegro's NC drill has no M48 at all: its tool table is the `; Holesize N. = <dia> ... PLATED|NON_PLATED
MM|INCH` comments (per-tool plating, and the classifier's answer when every tool agrees), M00 changes
tool in table order, and coordinates are fixed-width 3:5 mm. A file that states no unit anywhere and
whose tool sizes are all under 0.3 is read as inch — Allegro's bare `T1C.028F197S55` table — since no
0.028 mm drill exists.
No stack-up span is needed for a blind or buried drill: it finds pads on the layers it reaches and
none on the others, which is the truth without anything declaring it. The drill program itself can
arrive as Excellon or as a Gerber X2 drill layer (KiCad's `*-PTH-drl.gbr`, each hole a flashed
circle); `PcbAnalyzer` turns the latter into a `DrillDocument`, so both DFM checks see the holes
either way.

`MacroAperture.getShape()` (and `MacroPrimitive.toShape`) exist for this: a macro's outline is
nowhere in the file, only its primitives, and Altium's rounded-rectangle and octagonal pads catch
hundreds of drilled holes in the corpus. Measuring those to a bounding box would overstate the ring
in exactly the corner where it runs out. `renderer.svg.GerberShapes` still approximates a
non-circular flash by its bounds — it is for silhouettes and boolean work that outset and union what
they get, and its javadoc says so; the ring measurement needs the real edge and builds it itself.

Pass `AnalysisDepth.SPECIFICATION` when you only want the specification: layers whose geometry
cannot change it (silkscreen above all) are then classified but never parsed. Parsing a Gerber
costs memory proportional to what it draws — a 27 MB silkscreen needs ~1 GB of heap to build and
contributes nothing once the set has an outline. `FULL` (the default) measures every layer, and is
what you want if you are going to keep the per-layer bounds to align rendered SVGs.

## Writing Gerber, and exact pad outlines (stencil editing)

`writer.GerberWriter.write(doc)` writes any `GerberDocument` — parsed or built by hand — as RS-274X
with its X2 attributes, always mm in 4.6 (`%FSLAX46Y46*%`): the unit every parsed document is in,
at a 1 nm grid. It promises the same **image**, not the same text: comments, the source format and
step-and-repeat (already expanded by the parser) are gone. A macro aperture is written as a template
of its own with every expression **evaluated** (`MacroPrimitive.toGerber`), named
`<template>_D<code>`: that is what makes an inch macro come out right in mm, and the suffix is not
appended twice, so writing is stable from the second round trip on. A draw with a stroke scale gets
an aperture of the scaled size, because the parser never applies `%LS%` to a draw while another
reader may — which is also why the flash transform is reset before every draw, arc and region. A
region carries the aperture attributes in force at its `G36` (`Region.getApertureAttributes()`,
filled by the parser) so a pad drawn as a region keeps its `.AperFunction`. `GerberRoundTripTest`
checks object by object and as a whole image (dark added, clear subtracted, XOR ≈ 0) on a fixture
with every construct and on `test-gerber-suite`.

`edit.PadOutlines.of(doc)` is the **true** inked boundary of each dark object, which
`GerberShapes` deliberately is not (it boxes non-round apertures): macros from `getShape()`, flash
placement through `GraphicsTransform` (the renderer's mirror · rotate · scale), curves flattened to
`FLATNESS_MM` (5 µm), draws and arcs as their swept band, holes left out of the ring. One entry per
separate piece — a thermal is four — sorted largest first and then by position, because ties
otherwise reorder on floating-point noise between a document and its round trip. Standard flashes
report the aperture's own width/height and the angle its X axis ends up at; anything else gets its
minimum-area box, with a quarter turn always reported as 0° and the sides swapped. A shape is
`RECTANGLE` only if it has no hole and fills its minimum box with four corners. `edit.StrokeText`
exposes the STEP export's single-stroke font as segments for a stencil legend.

## Clearance and conductor width (issues #9 and #11)

`dfm.ClearanceDetector` (tightest gap between two nets on a layer) and `dfm.ConductorWidthDetector`
(narrowest copper on a layer, from the outline rather than the aperture table) answer the two
questions a fabricator's capability table asks that `minTrackWidthUm` cannot. Both run on
**exact geometry, never a raster and never a union**: `dfm.geometry.CopperGeometry` turns each
object into a `Capsule` (a segment swept by a disc — a round stroke, a round or obround pad, exact)
or a `PolygonShape` (regions, other pads, macros; arcs flattened at a 0.5 µm sagitta), and a
uniform `EdgeGrid` over every boundary makes each query cost its neighbourhood. A distance is one
`Capsule.distance`. The whole backplane runs in well under a second per layer in ~20 MB.

**Nets are geometric, and clears are the hard part.** `dfm.geometry.CopperNets` joins two objects
when they share a point that survives every clear drawn after the earlier of the two — decided
with *witness points* (boundary crossings, nudged-inside samples, and the points where a later
clear's boundary crosses one object inside the other), never a boolean. That last kind is what
connects a thermal spoke: the spoke starts inside the antipad, where the plane no longer exists,
and the only place they provably meet is on the antipad's edge. Subtracting a plane's 1 600
antipads with `java.awt.geom.Area` was measured at 15 s and quadratic; a plane is never
subtracted from. A `.N` name never joins copper — KiCad hands a knockout-text region the net of
whatever it wrote before, and unioning by name folded a signal net into ground — a component is
named for the majority of its objects, and two components the file names alike are simply not
measured against each other (a via and its pad on another layer are not a clearance).

**A reported gap is a real gap; the rules can only miss one.** A gap measured to a clear's edge
is credited to whatever copper survives just across it (`copperAt`); a gap measured to a dark edge
a later clear erased is dropped. The detectors take a **cutoff** because it bounds their cost
(each query costs its neighbourhood), not because a wide gap is uninteresting: whether 1.2 mm is
fine is the fabricator's rule, and the library's job is the number (issue #9, danyhm: "you assume
≥ 1 mm is ok"). So `PcbAnalyzer.reaching` widens it — 1 mm, then ×4 per round — until the check
answers or the reach exceeds the board's diagonal, for clearance, conductor width, copper-to-edge,
hole-to-copper and hole-to-hole alike. A check that cannot answer at any reach stops at once:
one measurable net on the layer (floating pieces left out), no region for a neck, a hole whose
nearest neighbour already overlaps it — without those stops a duplicated drill program widened
to 339 mm at O(n²) per round and took a minute. **A null minimum therefore means there was
nothing to measure, never "at least 1 mm"**, and the viewer shows no threshold of its own: every
length is given in mm and mil, with no verdict (the 0.15 mm annular-ring policy is an API
overload, not a display rule), and each DFM finding is a link that opens the layer view at its
coordinate with the layer shown and a marker drawn over the place.

**Slots are reported apart from holes.** `BoardSpecification.getMinSlotWidthMm()` is the smallest
tool any Excellon G85 slot is milled with (issue #21): a slot is routed, and a fabricator's floor
for a router bit (most say 1 mm) is well above its smallest drill.

**Width has two sources and a pad is neither.** Strokes are their aperture, whatever its shape.
A region's neck is the nearest facing edge of the same region (or of a clear cut into it) whose
connector runs through copper — and every false neck the corpus produced is a rule here: a
rectangle's corner (edges must face within 60° and the connector leave at 30° or steeper), an
apex rounded into micro-edges (edges joined by less boundary than the gap are a corner), KiCad's
sub-micrometre zigzags (edges under 2 µm are nobody's side), Altium's teardrop tails lying on
their pads (both ends must have bare laminate just outside), and a pour tapering to a point
(widths along an edge agree to a quarter, and the copper carries on for at least the width to
either side). The NDc top layer is the reference: a copper logo whose strokes neck to 30 µm and
whose eye sits 25 µm from its head — floating copper, so it counts only with
`floatingCopperInClearance(true)` — while the board's real minimum is a 56 µm neck in the `G1`
plane against a 0.1 mm aperture table, the disagreement the issue asks for. The results ride on `AnalyzedLayer` (`getClearance()`, `getConductorWidth()`,
and the two summary numbers) and survive `BoardSpecification.from(layers)` as numbers.

**A stroke is a conductor only where both its sides are copper edges.** EAGLE paints a pad it
rotates off the grid with a 0.1 mm brush, stroke beside stroke; each has copper on at least one
side, and the Arduino's top read 3.9 mil from them where its narrowest track is 8 mil. A stroke is
measured when, at a quarter, half or three quarters of some chord, laminate lies 1 µm beyond both
sides; a zero-length stroke is a dot, never a conductor.

## Floating copper and copper-to-edge

`dfm.FloatingCopperDetector` reports each `CopperNets` component that nothing connects to, and
`ConductorWidthDetector` leaves those pieces out — copper lettering is drawn with the finest brush on
a board. A piece is anchored by a flash, a `.P` pin attribute (KiCad's region pads), or an *anchor
point* on its surviving copper: plated hole centres and this side's mask openings (a painted pad
has no flash, only a mask opening). Every rule can only anchor, so a reported piece is really
unconnected. It needs the holes, so `PcbAnalyzer` runs it only when the set has a drill — and
measures drills and masks **before** copper (two passes over the files, layers kept in file order),
aligning the drills per copper layer because the set-wide alignment runs only at `correlate()`.
Positions are bounding-box centres, which is what HQDFM reports.

`dfm.EdgeClearanceDetector` measures copper to the `BoardProfile` — the centrelines of the outline
layers that *span* the board (≥ 90 % of the outline in both directions; DEPR's `.GM1` is lettering
the classifier calls an outline). Clears are handled as in the clearance check, and each entry is
sampled at several points, because an entry parallel to the edge has a whole stretch of "nearest"
points and the one `closestAxisPoints` picks can sit on a corner another object covers.

**Floating copper is left out of the clearance and drill-to-copper checks by default** — the
letters of copper lettering are separate pieces a stroke apart, and every gap between two read as a
clearance (the Arduino bottom's 6.4 mil, where its nets are 10 mil apart). HQDFM does the same.
`PcbAnalyzer.floatingCopperInClearance(true)` puts them back; the detectors take the
`FloatingCopperResult` as an optional last argument.

**The web viewer runs the library's pipeline, never its own.** `GerberViewerServer.appendPcbInfo`
hands its already-parsed documents to `PcbAnalyzer.analyzeParsed(List<ParsedLayer>)` — the same
two-pass analysis `analyze(files)` runs — and serialises the `BoardSpecification` it gets back
(`dfmFindings`: the worst 20 of each check, with layer, value and coordinate). A new check shows up in
the viewer by adding it to `appendDfmFindings` and the panel, not by calling a detector from the
server. `AnalyzeParsedTest` pins that both entry points agree.

## Holes: spacing and drill-to-copper

`dfm.HoleSpacingDetector` is the laminate between neighbouring holes' walls over the whole drill
program (plated and non-plated together — the drill does not care which file a hole came from),
each hole keeping its nearest neighbour. Holes that touch or overlap are **not** a spacing: EAGLE
drills a slot as a row of overlapping holes, and those land on `getOverlapping()`, out of the
minimum. It is set-level, so it rides on `BoardSpecification.getHoleSpacing()` and survives
`from(...)` only when passed in, like the annular ring.

`dfm.DrillClearanceDetector` is per copper layer: from each hole's wall to copper it must not
touch. The hole's own net is whatever copper survives at its centre (pad, or a plane it connects
to); anything else is foreign — another net's track ("PTH to trace"), the edge of the antipad a via
passes through, any copper around a non-plated hole. Clears as in the clearance check. The holes are
aligned per copper layer in `copperContext`, the same as the floating-copper anchors.

**Validated against HQDFM 4.6** (`HqdfmComparisonTest`): Arduino floating copper 9 at
(22.96, 28.99), conductor width 8.00 mil both layers, clearance 6.70 mil (HQDFM: 7.00); DEPR pad
spacing 5.90 mil at (51.60, 40.33), floating copper at (30.42, 69.41), planes at the board edge
(0.00), PTH ring 4.88 mil, hole-to-hole 15.65 mil at (51.60, 40.33), and hole-to-copper 7.82 mil at
each of HQDFM's three places — inner (162.06, 39.41), outer (161.69, 39.08), NPTH (99.77, 86.25). delta-gerber
finds two more DEPR floating regions HQDFM does not list, and does not share HQDFM's 1.01 mil via
ring (HQDFM appears to cut the via pads with the clears drawn *before* them).
