package com.deltaproto.deltagerber.spec;

import com.deltaproto.deltagerber.classify.LayerClassification;
import com.deltaproto.deltagerber.classify.LayerFunction;
import com.deltaproto.deltagerber.classify.LayerSide;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Which files of an upload are a second copy of the board.
 *
 * <p>A board has one top copper layer and one bottom copper layer. An upload with two of each is
 * not a board with twice the layers; it is the same board (or two boards) exported more than once:
 * <ul>
 *   <li>Altium's {@code Gerber/} and {@code GerberX2/} output folders zipped together;
 *   <li>an RS-274X set ({@code .GTL}) and a Gerber X2 set ({@code _Copper_Signal_Top.gbr}) written
 *       side by side into one folder;
 *   <li>one project exported twice under two base names;
 *   <li>only the copper exported twice, under two naming schemes, beside one set of everything
 *       else.
 * </ul>
 * Counted file by file such an upload reads as a four-layer board where it is a two-layer one, and
 * when the two exports do not share an origin the outline's extent spans both.
 *
 * <p>Detection reads each file's name and classification, and the
 * {@linkplain AnalyzedLayer#getStackPosition() stack position} a copper file states about itself
 * when there is one. All three travel with an {@link AnalyzedLayer}, so it gives the same answer
 * during {@link PcbAnalyzer#analyze analysis} and when a specification is
 * {@linkplain BoardSpecification#from(List) re-derived} from stored measurements.
 *
 * <p>There are two ways in, and no copper position may occur more than {@code k} times either way:
 * <ul>
 *   <li>top and bottom copper each occur {@code k ≥ 2} times — read from names and
 *       classifications alone;
 *   <li>{@code k ≥ 2} copper files state the same stack position ({@code Copper,L2} twice). A
 *       file knows its own layer number, so this holds whatever the rest of the upload looks
 *       like: two tops beside one bottom, or only an inner layer exported twice.
 * </ul>
 * A position that repeats by name only, while top and bottom copper do not, is left alone: see
 * the last paragraph.
 *
 * <p>The {@code k} files of the repeated position — top copper when it is one — then seed
 * {@code k} sets; every other copper file joins the set whose files its path resembles most, one per stack position, and
 * every other file joins a set only when its path resembles one more than any other — a drill file
 * or a drawing that sits equally close to all of them is shared. The set with the most copper
 * layers, then the most files, is the {@linkplain #primary() board}; a file of another set is
 * {@linkplain #isSuperseded superseded} when the board has that layer itself.
 *
 * <p>An inner position that repeats while the outer layers do not is left alone: a signal layer
 * and a plane of one board can legitimately both be read as "inner 1".
 */
public final class DuplicateSets {

    /** Marks a file that belongs to no set in particular. */
    public static final int SHARED = -1;

    private static final DuplicateSets NONE = new DuplicateSets(new int[0], new boolean[0], 1, 0);

    /** Sharing a folder counts by itself, before any of the name is compared. */
    private static final int SAME_FOLDER = 1;

    private final int[] setOf;
    private final boolean[] superseded;
    private final int count;
    private final int primary;

    private DuplicateSets(int[] setOf, boolean[] superseded, int count, int primary) {
        this.setOf = setOf;
        this.superseded = superseded;
        this.count = count;
        this.primary = primary;
    }

    /** As {@link #detect(List, List)}, over layers that are already analysed. */
    public static DuplicateSets of(List<AnalyzedLayer> layers) {
        if (layers == null || layers.isEmpty()) {
            return NONE;
        }
        List<String> names = new ArrayList<>(layers.size());
        List<LayerClassification> classifications = new ArrayList<>(layers.size());
        List<Integer> positions = new ArrayList<>(layers.size());
        for (AnalyzedLayer layer : layers) {
            names.add(layer.getFileName());
            classifications.add(new LayerClassification(null, layer.getFunction(), layer.getSide(),
                    isInnerCopper(layer.getFunction(), layer.getSide()) ? layer.getLayerNumber() : null));
            positions.add(layer.getStackPosition());
        }
        return detect(names, classifications, positions);
    }

    /** As {@link #detect(List, List, List)}, for files that state no stack position. */
    public static DuplicateSets detect(List<String> fileNames, List<LayerClassification> classifications) {
        return detect(fileNames, classifications, null);
    }

    /**
     * Sort an upload into the sets it holds.
     *
     * @param fileNames       every file's name, with its folder when the upload had folders
     * @param classifications what each file is, in the same order; a null entry is an unknown file
     * @param stackPositions  the position in the copper stack each copper file states about itself
     *                        (1 is the top copper), in the same order; null, or a null entry, where
     *                        none is stated
     */
    public static DuplicateSets detect(List<String> fileNames, List<LayerClassification> classifications,
                                       List<Integer> stackPositions) {
        int n = fileNames == null ? 0 : fileNames.size();
        if (n == 0 || classifications == null || classifications.size() != n) {
            return NONE;
        }

        boolean stated = stackPositions != null && stackPositions.size() == n;

        // Copper files by stack position, in file order: top, bottom, then the inner layers.
        Map<String, List<Integer>> slots = new LinkedHashMap<>();
        slots.put(LayerSide.TOP.name(), new ArrayList<>());
        slots.put(LayerSide.BOTTOM.name(), new ArrayList<>());
        for (int i = 0; i < n; i++) {
            LayerClassification c = classifications.get(i);
            if (c != null && c.function() != null && c.function().isCopper() && c.side() != null) {
                slots.computeIfAbsent(slot(c), key -> new ArrayList<>()).add(i);
            }
        }
        List<Integer> tops = slots.get(LayerSide.TOP.name());
        List<Integer> bottoms = slots.get(LayerSide.BOTTOM.name());

        // The position that holds the copies, and how many there are.
        List<Integer> seeds = null;
        if (tops.size() >= 2 && tops.size() == bottoms.size()) {
            seeds = tops;
        } else if (stated) {
            for (List<Integer> slot : slots.values()) {
                if (slot.size() >= 2 && (seeds == null || slot.size() > seeds.size())
                        && statesOnePosition(slot, stackPositions)) {
                    seeds = slot;
                }
            }
        }
        if (seeds == null) {
            return NONE;
        }
        int k = seeds.size();
        for (List<Integer> slot : slots.values()) {
            if (slot.size() > k) {
                return NONE;
            }
        }

        String[] paths = new String[n];
        for (int i = 0; i < n; i++) {
            paths[i] = fileNames.get(i) == null ? "" : fileNames.get(i).replace('\\', '/').toLowerCase(Locale.ROOT);
        }

        int[] setOf = new int[n];
        Arrays.fill(setOf, SHARED);
        List<List<Integer>> members = new ArrayList<>(k);
        for (int s = 0; s < k; s++) {
            setOf[seeds.get(s)] = s;
            members.add(new ArrayList<>(List.of(seeds.get(s))));
        }

        // The rest of the copper: per stack position, the closest file-to-set pair first, and no
        // set takes a position twice. The outer layers go first, so every set holds both ends of
        // its naming scheme before the inner layers are matched against it.
        List<List<Integer>> rest = new ArrayList<>();
        for (List<Integer> slot : slots.values()) {
            if (slot != seeds) {
                rest.add(slot);
            }
        }
        int[] copper = new int[k];
        Arrays.fill(copper, 1);
        for (List<Integer> slot : rest) {
            List<Integer> files = new ArrayList<>(slot);
            boolean[] taken = new boolean[k];
            int[] joined = new int[k];
            while (!files.isEmpty()) {
                int bestFile = -1;
                int bestSet = -1;
                int best = -1;
                for (int f = 0; f < files.size(); f++) {
                    for (int s = 0; s < k; s++) {
                        int a = taken[s] ? -1 : affinity(paths, files.get(f), members.get(s));
                        if (a > best) {
                            best = a;
                            bestFile = f;
                            bestSet = s;
                        }
                    }
                }
                int file = files.remove(bestFile);
                taken[bestSet] = true;
                setOf[file] = bestSet;
                joined[bestSet] = file + 1;
                copper[bestSet]++;
            }
            // Joined only once the whole position is placed: a set's new member must not pull
            // the position's other file towards it.
            for (int s = 0; s < k; s++) {
                if (joined[s] > 0) {
                    members.get(s).add(joined[s] - 1);
                }
            }
        }

        // Everything else belongs to the one set it resembles most, or to none.
        int[] size = copper.clone();
        for (int i = 0; i < n; i++) {
            if (setOf[i] != SHARED || isCopper(classifications.get(i))) {
                continue;
            }
            int best = -1;
            int bestSet = SHARED;
            boolean tie = false;
            for (int s = 0; s < k; s++) {
                int a = affinity(paths, i, members.get(s));
                if (a > best) {
                    best = a;
                    bestSet = s;
                    tie = false;
                } else if (a == best) {
                    tie = true;
                }
            }
            if (!tie) {
                setOf[i] = bestSet;
                size[bestSet]++;
            }
        }

        int primary = 0;
        for (int s = 1; s < k; s++) {
            if (copper[s] > copper[primary] || copper[s] == copper[primary] && size[s] > size[primary]) {
                primary = s;
            }
        }

        // A copy is only set aside when the board keeps a layer of that kind: the one drill file
        // or outline of an upload stays in play even when it was exported with the other set.
        boolean[] superseded = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (setOf[i] == SHARED || setOf[i] == primary) {
                continue;
            }
            LayerClassification c = classifications.get(i);
            superseded[i] = isCopper(c);
            for (int j = 0; j < n && !superseded[i]; j++) {
                superseded[i] = (setOf[j] == SHARED || setOf[j] == primary) && sameKind(c, classifications.get(j));
            }
        }
        return new DuplicateSets(setOf, superseded, k, primary);
    }

    /** How many copies of the board the upload holds; 1 for an ordinary upload. */
    public int count() {
        return count;
    }

    /** True when the upload holds more than one copy of the board. */
    public boolean found() {
        return count > 1;
    }

    /** The set taken to be the board: the one with the most copper layers, then the most files. */
    public int primary() {
        return primary;
    }

    /** The set file {@code index} belongs to, or {@link #SHARED} when it belongs to none alone. */
    public int setOf(int index) {
        return index >= 0 && index < setOf.length ? setOf[index] : SHARED;
    }

    /**
     * True when file {@code index} is a second copy of a layer the {@linkplain #primary() board}
     * already has: it belongs to another set, and the board's own set (or the files shared by all)
     * has that layer too. It says nothing more about the board.
     */
    public boolean isSuperseded(int index) {
        return index >= 0 && index < superseded.length && superseded[index];
    }

    /** Two files that are the same layer of a board: any two drill files, else same function and side. */
    private static boolean sameKind(LayerClassification a, LayerClassification b) {
        if (a == null || b == null || a.function() == null || b.function() == null) {
            return false;
        }
        if (a.function().isDrill() || b.function().isDrill()) {
            return a.function().isDrill() && b.function().isDrill();
        }
        return a.function() == b.function() && a.function() != LayerFunction.UNKNOWN && a.side() == b.side();
    }

    /** True when every file of a position states that position itself, and all state the same one. */
    private static boolean statesOnePosition(List<Integer> slot, List<Integer> stackPositions) {
        Integer first = stackPositions.get(slot.get(0));
        if (first == null) {
            return false;
        }
        for (int file : slot) {
            if (!first.equals(stackPositions.get(file))) {
                return false;
            }
        }
        return true;
    }

    private static String slot(LayerClassification c) {
        return c.side() == LayerSide.INNER ? "INNER:" + c.number() : c.side().name();
    }

    private static boolean isCopper(LayerClassification c) {
        return c != null && c.function() != null && c.function().isCopper();
    }

    private static boolean isInnerCopper(LayerFunction function, LayerSide side) {
        return function != null && function.isCopper() && side == LayerSide.INNER;
    }

    /** How much a file's path resembles the closest of a set's files. */
    private static int affinity(String[] paths, int file, List<Integer> set) {
        int best = 0;
        for (int member : set) {
            best = Math.max(best, affinity(paths[file], paths[member]));
        }
        return best;
    }

    private static int affinity(String a, String b) {
        int slashA = a.lastIndexOf('/');
        int slashB = b.lastIndexOf('/');
        boolean sameFolder = slashA == slashB && a.regionMatches(0, b, 0, slashA + 1);
        if (!sameFolder) {
            // Another folder says nothing: "Gerber Drill/" is no closer to "Gerber Files/" than to
            // "Gerber X2 Files/", and a name the two exports share ("PCB1.GTL" beside
            // "PCB1_Copper_Signal_Top.gbr") must not pass for closeness either.
            return 0;
        }
        return SAME_FOLDER + commonPrefix(a, slashA + 1, a.length(), b, slashB + 1, b.length());
    }

    private static int commonPrefix(String a, int fromA, int toA, String b, int fromB, int toB) {
        int n = Math.min(toA - fromA, toB - fromB);
        int i = 0;
        while (i < n && a.charAt(fromA + i) == b.charAt(fromB + i)) {
            i++;
        }
        return i;
    }
}
