import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Random;

/**
 * "Silhouette Labyrinth" maze generator.
 *
 * The player picks an object (Easter Egg, Pumpkin, Christmas Tree, Augustana Quad
 * or Dragon). The maze is generated so that when you zoom out, the walls draw that
 * object, and the treasure sits at the object's focal point.
 *
 * @author YOU
 *
 * A.I. USAGE (draft: edit so it matches exactly what you did):
 *   - Human-designed: the concept and design document: the player chooses an
 *     object, the maze draws that object when zoomed out, a double-walled outline
 *     cycle, portals used as visual markers, trees used both as burnable gates and
 *     decoration, the treasure at the object's focal point, and difficulty that
 *     varies by object. We also chose the five objects.
 *   - A.I.-written: all of the Java code in this file (and the shape-picker dialog
 *     in MainForGameTesting.java) was written by Claude (Anthropic, Opus model)
 *     from that design document. Claude also tested it on thousands of seeds and
 *     sizes, rendered preview images, and revised the drawing (thick rock outlines
 *     and rock lines) when the first version's shapes were hard to see.
 *   - No lines of code in this file were written by hand.
 *
 * KEY POINTS OF THE ALGORITHM
 *
 *  1. Template + randomness. Each object is a "template": a function that, given a
 *     point in a normalized world box, says which ZONE the point belongs to
 *     (0 = outside the object, a positive number = a part of the object such as a
 *     pumpkin lobe or a tree tier, PATH = an open corridor such as a garland or a
 *     quad sidewalk, SOLID = solid rock such as a jack-o'-lantern eye or a building).
 *     Every template is built with random parameters (number of lobes/tiers, stripe
 *     styles, wing angles, sizes, offsets...) so each seed gives a different but
 *     recognizable object.
 *
 *  2. Rasterize onto the room lattice. Rooms are the odd (x, y) cells; the cells
 *     between rooms are walls that can be opened. Each room takes the zone of the
 *     template at its center. The template is scaled to fit the grid while keeping
 *     its proportions.
 *
 *  3. The outline cycle (double walls). Every room inside the object that touches
 *     the outside becomes part of a RING corridor whose rooms are all opened to each
 *     other. With walls on both sides it forms a loop that traces the silhouette:
 *     two parallel walls with a path between them, which is what makes the object
 *     readable when zoomed out.
 *
 *  4. A different labyrinth texture per region. Each connected group of rooms of
 *     the same zone gets its own perfect maze: inside the object a recursive
 *     backtracker (long winding corridors, labyrinth feel), outside a randomized
 *     Prim's algorithm (short, bushy dead ends). The contrast in texture also helps
 *     the shape stand out.
 *
 *  5. Stitching regions together (Kruskal on regions). All walls between two
 *     different regions are shuffled, and a union-find structure opens exactly
 *     enough of them to connect everything. That guarantees a path to the treasure.
 *     Doors through the outline are always TREES (the dragon must burn its way into
 *     the object). The treasure "vault" can never be entered straight from outside,
 *     and its doors are always trees too. Depending on difficulty a few extra
 *     gates, doors and tree loops are added.
 *
 *  6. Decoration. Templates can ask for decorative trees (pumpkin stem and vine,
 *     Easter-egg flower band, forest floor, tree-lined quad). Trees are always
 *     passable after burning, so they never break solvability.
 *
 *  7. Portals as markers. Portal exits are placed on landmark points of the object
 *     (pumpkin outline, Christmas ornaments, egg polka dots, dragon wing tips and
 *     claws, quad corners). Their entrances go on dead ends outside the object
 *     (shortcuts). On harder objects a few "detour" portals hidden in dead ends
 *     inside the object send you back outside, so you have to walk in again.
 *     Entrances only replace dead-end rooms, so they never cut a corridor.
 *
 *  8. Start and verification. A BFS from the treasure (walking only, no portals)
 *     finds the outside rooms farthest from it; the start is a random one of
 *     those. Two final checks use the game's rules (walls block, trees can be
 *     burnt, portal entrances teleport one way):
 *       - a forward BFS from the start proves the treasure is reachable;
 *       - a backward BFS from the treasure finds every cell that can still reach
 *         it, and every cell reachable from the start must be one of them. So no
 *         portal (or anything else) can ever strand the player.
 *
 * VIDEO HELPER: call setRecordStages(true) before generate(...), then
 * writeStageFiles("levels/stage") to save the maze as it is built
 * (template, carving frames, joining regions, loops and trees, final level).
 *
 * Use new CreativeMazeGenerator(Shape.PUMPKIN) to choose the object, or
 * new CreativeMazeGenerator() to let the seed choose it. Shapes are clearest at
 * 41 x 41 and above.
 */
public class CreativeMazeGenerator implements MazeGenerator {

    /** The objects the player can choose from. */
    public enum Shape {
        EASTER_EGG("Easter Egg", 1),
        PUMPKIN("Pumpkin", 2),
        CHRISTMAS_TREE("Christmas Tree", 2),
        AUGUSTANA_QUAD("Augustana Quad", 2),
        DRAGON("Dragon", 3);

        public final String label;
        /** 1 = easy, 2 = medium, 3 = hard. */
        public final int difficulty;

        Shape(String label, int difficulty) {
            this.label = label;
            this.difficulty = difficulty;
        }

        @Override
        public String toString() {
            String[] names = {"", "easy", "medium", "hard"};
            return label + " (" + names[difficulty] + ")";
        }
    }

    private final Shape fixedShape;
    private Shape lastShape;
    private boolean recordStages;
    private final List<String> stageNames = new ArrayList<>();
    private final List<char[][]> stageGrids = new ArrayList<>();

    /** The seed chooses the object. */
    public CreativeMazeGenerator() {
        this(null);
    }

    /** Always builds the given object (null = let the seed choose). */
    public CreativeMazeGenerator(Shape shape) {
        this.fixedShape = shape;
    }

    /** The object used by the most recent call to generate. */
    public Shape getLastShape() {
        return lastShape;
    }

    /** Turn on to keep snapshots of the maze as it is built (for explaining the algorithm). */
    public void setRecordStages(boolean on) {
        recordStages = on;
    }

    /** Names of the snapshots kept by the most recent generate call. */
    public List<String> getStageNames() {
        return new ArrayList<>(stageNames);
    }

    /**
     * Writes each snapshot of the most recent generate call as a level-format text
     * file: prefix_000_Template.txt, prefix_001_Carving.txt, ...
     */
    public void writeStageFiles(String prefix) throws java.io.IOException {
        for (int i = 0; i < stageGrids.size(); i++) {
            String name = stageNames.get(i).replaceAll("[^A-Za-z0-9]+", "_");
            String file = String.format("%s_%03d_%s.txt", prefix, i, name);
            try (java.io.PrintWriter out = new java.io.PrintWriter(new java.io.FileWriter(file))) {
                for (char[] row : stageGrids.get(i)) out.println(new String(row));
            }
        }
    }

    @Override
    public MazeGrid generate(long seed, int width, int height) {
        if (width < 9 || width % 2 == 0) {
            throw new IllegalArgumentException("Width must be odd and >= 9. Got: " + width);
        }
        if (height < 9 || height % 2 == 0) {
            throw new IllegalArgumentException("Height must be odd and >= 9. Got: " + height);
        }

        Random rnd = new Random(seed);
        Shape shape = fixedShape;
        if (shape == null) {
            shape = Shape.values()[rnd.nextInt(Shape.values().length)];
        }
        lastShape = shape;
        stageNames.clear();
        stageGrids.clear();

        Template template = createTemplate(shape, rnd);
        Builder builder = new Builder(width, height, shape.difficulty, template, rnd);
        if (recordStages) {
            builder.stageNames = stageNames;
            builder.stageGrids = stageGrids;
        }
        char[][] g = builder.build();

        MazeGrid maze = new MazeGrid(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                maze.setCell(x, y, g[y][x]);
            }
        }
        maze.rebuildSpecialCellMaps();
        return maze;
    }

    // =====================================================================
    //  Zone codes returned by templates
    // =====================================================================

    static final int OUTSIDE = 0;
    static final int PATH = -1;
    static final int SOLID = -2;
    static final int LINE = -3;   // a thin rock line drawn by the template (e.g. sidewalk edges)

    // Room kinds used by the builder
    private static final int K_OUT = 0;    // outside the object
    private static final int K_CORR = 1;   // open corridor: outline ring or template path
    private static final int K_ZONE = 2;   // labyrinth inside the object
    private static final int K_SOLID = 3;  // filled with rock
    private static final int K_BAND = 4;   // rock line (outline or part boundary) that gates can cross

    private static Template createTemplate(Shape shape, Random r) {
        switch (shape) {
            case EASTER_EGG:
                return new Egg(r);
            case PUMPKIN:
                return new Pumpkin(r);
            case CHRISTMAS_TREE:
                return new ChristmasTree(r);
            case AUGUSTANA_QUAD:
                return new Quad(r);
            default:
                return new Dragon(r);
        }
    }

    // =====================================================================
    //  The builder: turns a template into a maze
    // =====================================================================

    private static final class Builder {
        final int W, H, RW, RH, N;
        final int diff;
        final Template t;
        final Random rnd;
        final char[][] g;
        List<String> stageNames;   // non-null only when recording snapshots
        List<char[][]> stageGrids;
        int carveSteps, frameStep;

        // world <-> grid mapping: worldX = (cellX - ox) / scale
        double ox, oy, scale;

        int[] cls;    // template zone per room
        int[] kind;   // K_* per room
        int[] comp;   // region id per room (-1 = solid)
        int compCount;
        int[] compKind, compKey;
        int[] compStart, compRooms; // rooms grouped by region

        // difficulty settings                     easy   medium  hard
        final int targetGates;          //            3      2       1
        final double loopFraction;      //          .08    .04    .015
        final double treeDoorChance;    //          .15    .30     .45
        final double extraDoorChance;   //          .50    .20     .00
        final int maxDoorsPerPair;      //            3      2       1

        Builder(int w, int h, int difficulty, Template t, Random rnd) {
            this.W = w;
            this.H = h;
            this.RW = (w - 1) / 2;
            this.RH = (h - 1) / 2;
            this.N = RW * RH;
            this.diff = difficulty;
            this.t = t;
            this.rnd = rnd;
            this.g = new char[h][w];
            targetGates = new int[]{0, 3, 2, 1}[difficulty];
            loopFraction = new double[]{0, 0.08, 0.04, 0.015}[difficulty];
            treeDoorChance = new double[]{0, 0.15, 0.30, 0.45}[difficulty];
            extraDoorChance = new double[]{0, 0.50, 0.20, 0.0}[difficulty];
            maxDoorsPerPair = new int[]{0, 3, 2, 1}[difficulty];
        }

        void snap(String name) {
            if (stageGrids == null) return;
            char[][] copy = new char[H][];
            for (int y = 0; y < H; y++) copy[y] = g[y].clone();
            stageNames.add(name);
            stageGrids.add(copy);
        }

        /** Snapshot of the picture alone: rock lines and solid parts on an empty field. */
        void snapTemplate() {
            if (stageGrids == null) return;
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    g[y][x] = (x == 0 || y == 0 || x == W - 1 || y == H - 1) ? '#' : '.';
                }
            }
            for (int id = 0; id < N; id++) {
                if (kind[id] != K_BAND && kind[id] != K_SOLID) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) g[cy(id) + dy][cx(id) + dx] = '#';
                }
            }
            snap("1 Template drawn");
            frameStep = Math.max(1, N / 30);
        }

        int rx(int id) { return id % RW; }
        int ry(int id) { return id / RW; }
        int cx(int id) { return 2 * rx(id) + 1; }
        int cy(int id) { return 2 * ry(id) + 1; }
        double wx(double cellX) { return (cellX - ox) / scale; }
        double wy(double cellY) { return (cellY - oy) / scale; }

        char[][] build() {
            fitTemplate();
            classifyRooms();
            snapTemplate();
            buildRegions();
            carveRegions();
            snap("2 Every region carved");
            connectRegions();
            snap("3 Regions joined by tree gates");
            addLoops();
            decorate();
            snap("4 Tree loops and decoration");
            int treasure = placeTreasure();
            placePortals(treasure);
            placeStartAndVerify(treasure);
            return g;
        }

        // ---------- 1. scale the template into the grid ----------
        void fitTemplate() {
            int margin = Math.max(2, (int) Math.round(Math.min(W, H) * 0.04));
            double availW = Math.max(2, W - 2 - 2 * margin);
            double availH = Math.max(2, H - 2 - 2 * margin);
            double fill = 0.90 + rnd.nextDouble() * 0.08;
            double boxH = Math.min(availH, availW / t.aspect) * fill;
            double boxW = boxH * t.aspect;
            scale = boxH / 2.0;
            ox = (W - 1) / 2.0 + jit(rnd, Math.max(0, (availW - boxW) / 2));
            oy = (H - 1) / 2.0 + jit(rnd, Math.max(0, (availH - boxH) / 2));
            t.cell = 1.0 / scale;
            t.finish();
        }

        // ---------- 2. which zone / kind is each room ----------
        void classifyRooms() {
            cls = new int[N];
            kind = new int[N];
            for (int id = 0; id < N; id++) {
                cls[id] = t.zone(wx(cx(id)), wy(cy(id)));
            }
            boolean[] outline = new boolean[N];
            for (int id = 0; id < N; id++) {
                int c = cls[id];
                if (c == SOLID) kind[id] = K_SOLID;
                else if (c == OUTSIDE) kind[id] = K_OUT;
                else if (c != t.focalZone && touchesOutside(id)) {
                    kind[id] = K_BAND;                                 // thick outline wall
                    outline[id] = true;
                } else if (c == PATH) kind[id] = K_CORR;
                else if (c == LINE) kind[id] = K_BAND;
                else kind[id] = K_ZONE;
            }
            // Boundaries between two parts of the object become thin rock lines
            // (pumpkin ribs, tree tiers, egg stripes, wing bones...). The vault
            // keeps its rooms; its neighbours become the line instead.
            for (int id = 0; id < N; id++) {
                if (kind[id] != K_ZONE || cls[id] == t.focalZone) continue;
                for (int nb : neighbors(id)) {
                    if (nb < 0 || cls[nb] <= 0 || cls[nb] == cls[id]) continue;
                    if (kind[nb] != K_ZONE && kind[nb] != K_BAND) continue;
                    if (cls[nb] == t.focalZone || cls[id] > cls[nb]) {
                        kind[id] = K_BAND;
                        break;
                    }
                }
            }
            // The outline cycle: every labyrinth room hugging the outline wall is
            // opened up into one corridor that runs all the way around the object.
            for (int id = 0; id < N; id++) {
                if (kind[id] != K_ZONE || cls[id] == t.focalZone) continue;
                if (nearOutline(id, outline)) kind[id] = K_CORR;
            }
            // Safety: keep only the largest connected group of non-solid rooms.
            int[] mark = new int[N];
            java.util.Arrays.fill(mark, -1);
            int bestLabel = -1, bestSize = 0, label = 0;
            int[] queue = new int[N];
            for (int s = 0; s < N; s++) {
                if (kind[s] == K_SOLID || mark[s] != -1) continue;
                int head = 0, tail = 0, size = 0;
                queue[tail++] = s;
                mark[s] = label;
                while (head < tail) {
                    int cur = queue[head++];
                    size++;
                    for (int nb : neighbors(cur)) {
                        if (nb >= 0 && kind[nb] != K_SOLID && mark[nb] == -1) {
                            mark[nb] = label;
                            queue[tail++] = nb;
                        }
                    }
                }
                if (size > bestSize) {
                    bestSize = size;
                    bestLabel = label;
                }
                label++;
            }
            for (int id = 0; id < N; id++) {
                if (kind[id] != K_SOLID && mark[id] != bestLabel) kind[id] = K_SOLID;
            }
        }

        /** A room of the object with a lattice neighbour outside the object (or off the grid). */
        boolean touchesOutside(int id) {
            for (int nb : neighbors(id)) {
                if (nb < 0 || cls[nb] == OUTSIDE) return true;
            }
            return false;
        }

        /** Any of the 8 surrounding rooms is part of the outline wall. */
        boolean nearOutline(int id, boolean[] outline) {
            int x = rx(id), y = ry(id);
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx, ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= RW || ny >= RH) continue;
                    if (outline[ny * RW + nx]) return true;
                }
            }
            return false;
        }

        /** The four lattice neighbours of a room (-1 when off the grid). */
        int[] neighbors(int id) {
            int x = rx(id), y = ry(id);
            return new int[]{
                    x + 1 < RW ? id + 1 : -1,
                    x > 0 ? id - 1 : -1,
                    y + 1 < RH ? id + RW : -1,
                    y > 0 ? id - RW : -1};
        }

        int groupKey(int id) {
            switch (kind[id]) {
                case K_OUT: return 0;
                case K_CORR: return -1;
                case K_ZONE: return cls[id];
                default: return Integer.MIN_VALUE;
            }
        }

        // ---------- 3. connected regions of same-kind rooms ----------
        void buildRegions() {
            comp = new int[N];
            java.util.Arrays.fill(comp, -1);
            List<Integer> kinds = new ArrayList<>();
            List<Integer> keys = new ArrayList<>();
            int[] queue = new int[N];
            for (int s = 0; s < N; s++) {
                if (kind[s] == K_SOLID || kind[s] == K_BAND || comp[s] != -1) continue;
                int c = kinds.size();
                kinds.add(kind[s]);
                keys.add(groupKey(s));
                int key = groupKey(s);
                int head = 0, tail = 0;
                queue[tail++] = s;
                comp[s] = c;
                while (head < tail) {
                    int cur = queue[head++];
                    for (int nb : neighbors(cur)) {
                        if (nb >= 0 && comp[nb] == -1 && kind[nb] != K_SOLID && groupKey(nb) == key) {
                            comp[nb] = c;
                            queue[tail++] = nb;
                        }
                    }
                }
            }
            compCount = kinds.size();
            compKind = new int[compCount];
            compKey = new int[compCount];
            for (int i = 0; i < compCount; i++) {
                compKind[i] = kinds.get(i);
                compKey[i] = keys.get(i);
            }
            // group rooms by region (counting sort)
            compStart = new int[compCount + 1];
            for (int id = 0; id < N; id++) if (comp[id] >= 0) compStart[comp[id] + 1]++;
            for (int i = 0; i < compCount; i++) compStart[i + 1] += compStart[i];
            compRooms = new int[compStart[compCount]];
            int[] fillPos = java.util.Arrays.copyOf(compStart, compCount);
            for (int id = 0; id < N; id++) if (comp[id] >= 0) compRooms[fillPos[comp[id]]++] = id;
        }

        // ---------- 4. carve each region ----------
        void carveRegions() {
            for (char[] row : g) java.util.Arrays.fill(row, '#');
            for (int id = 0; id < N; id++) {
                if (kind[id] != K_SOLID && kind[id] != K_BAND) g[cy(id)][cx(id)] = '.';
            }
            boolean[] visited = new boolean[N];
            int[] active = new int[N];
            for (int c = 0; c < compCount; c++) {
                int from = compStart[c], to = compStart[c + 1];
                if (compKind[c] == K_CORR) {
                    // open corridor: every pair of neighbouring rooms is connected
                    for (int i = from; i < to; i++) {
                        int id = compRooms[i];
                        int right = rx(id) + 1 < RW ? id + 1 : -1;
                        int down = ry(id) + 1 < RH ? id + RW : -1;
                        if (right >= 0 && comp[right] == c) openBetween(id, right, '.');
                        if (down >= 0 && comp[down] == c) openBetween(id, down, '.');
                    }
                    continue;
                }
                // growing tree: newest = recursive backtracker, random = Prim's
                boolean prim = compKind[c] == K_OUT;
                int start = compRooms[from + rnd.nextInt(to - from)];
                int n = 0;
                active[n++] = start;
                visited[start] = true;
                int[] options = new int[4];
                while (n > 0) {
                    int idx = prim ? rnd.nextInt(n) : n - 1;
                    int cur = active[idx];
                    int k = 0;
                    for (int nb : neighbors(cur)) {
                        if (nb >= 0 && comp[nb] == c && !visited[nb]) options[k++] = nb;
                    }
                    if (k == 0) {
                        active[idx] = active[--n];
                        continue;
                    }
                    int next = options[rnd.nextInt(k)];
                    openBetween(cur, next, '.');
                    if (stageGrids != null && ++carveSteps % frameStep == 0) snap("2 Carving regions");
                    visited[next] = true;
                    active[n++] = next;
                }
            }
        }

        void openBetween(int a, int b, char c) {
            g[(cy(a) + cy(b)) / 2][(cx(a) + cx(b)) / 2] = c;
        }

        // ---------- 5. connect the regions (Kruskal over regions) ----------
        final List<int[]> gates = new ArrayList<>();

        void connectRegions() {
            // Candidate doors: {regionA, regionB, x1, y1, [x2, y2, x3, y3]} = the cells to open.
            // Either a single wall between two neighbouring regions, or a passage
            // straight through one room of a rock line (room + the two walls beside it).
            List<int[]> cand = new ArrayList<>();
            for (int id = 0; id < N; id++) {
                if (comp[id] >= 0) {
                    int right = rx(id) + 1 < RW ? id + 1 : -1;
                    int down = ry(id) + 1 < RH ? id + RW : -1;
                    for (int nb : new int[]{right, down}) {
                        if (nb >= 0 && comp[nb] >= 0 && comp[nb] != comp[id]) {
                            cand.add(new int[]{comp[id], comp[nb], (cx(id) + cx(nb)) / 2, (cy(id) + cy(nb)) / 2});
                        }
                    }
                } else if (kind[id] == K_BAND) {
                    int[] nbs = neighbors(id);
                    for (int i = 0; i < 4; i++) {
                        for (int j = i + 1; j < 4; j++) {
                            int a = nbs[i], b = nbs[j];
                            if (a < 0 || b < 0 || comp[a] < 0 || comp[b] < 0 || comp[a] == comp[b]) continue;
                            cand.add(new int[]{comp[a], comp[b], cx(id), cy(id),
                                    (cx(id) + cx(a)) / 2, (cy(id) + cy(a)) / 2,
                                    (cx(id) + cx(b)) / 2, (cy(id) + cy(b)) / 2});
                        }
                    }
                }
            }
            Collections.shuffle(cand, rnd);

            int[] parent = new int[compCount];
            for (int i = 0; i < compCount; i++) parent[i] = i;
            HashMap<Long, Integer> doorsPerPair = new HashMap<>();

            // pass 1: never let the outside open straight into the treasure vault
            for (int[] e : cand) {
                if (isVaultOutline(e)) continue;
                if (union(parent, e[0], e[1])) openDoor(e, doorsPerPair);
            }
            // pass 2: connect anything still separate
            for (int[] e : cand) {
                if (union(parent, e[0], e[1])) openDoor(e, doorsPerPair);
            }
            // pass 3 (safety net): tunnel through rock lines for regions still cut off
            linkLeftovers(parent);

            // extra gates through the outline, spread out
            int minGap = Math.max(6, (W + H) / 8);
            for (int[] e : cand) {
                if (gates.size() >= targetGates) break;
                if (!isOutline(e) || isVaultOutline(e) || !allWall(e)) continue;
                boolean farEnough = true;
                for (int[] q : gates) {
                    if (Math.abs(q[0] - e[2]) + Math.abs(q[1] - e[3]) < minGap) {
                        farEnough = false;
                        break;
                    }
                }
                if (farEnough) openDoor(e, doorsPerPair);
            }
            // extra doors between inner regions (more routes on easier objects)
            if (extraDoorChance > 0) {
                for (int[] e : cand) {
                    if (isOutline(e) || !allWall(e)) continue;
                    if (isVault(e[0]) || isVault(e[1])) continue;
                    long key = pairKey(e);
                    if (doorsPerPair.getOrDefault(key, 0) >= maxDoorsPerPair) continue;
                    if (rnd.nextDouble() < extraDoorChance) openDoor(e, doorsPerPair);
                }
            }
        }

        boolean allWall(int[] e) {
            for (int i = 2; i < e.length; i += 2) {
                if (g[e[i + 1]][e[i]] != '#') return false;
            }
            return true;
        }

        /** Connects any region not yet joined to the rest by a burnable tunnel through rock lines. */
        void linkLeftovers(int[] parent) {
            int main = -1;
            for (int c = 0; c < compCount; c++) {
                if (compKind[c] == K_OUT) {
                    main = c;
                    break;
                }
            }
            if (main < 0) main = 0;
            int[] prev = new int[N];
            int[] queue = new int[N];
            for (int c = 0; c < compCount; c++) {
                if (find(parent, c) == find(parent, main)) continue;
                java.util.Arrays.fill(prev, -2);
                int head = 0, tail = 0;
                for (int i = compStart[c]; i < compStart[c + 1]; i++) {
                    queue[tail++] = compRooms[i];
                    prev[compRooms[i]] = -1;
                }
                int found = -1;
                while (head < tail && found < 0) {
                    int cur = queue[head++];
                    for (int nb : neighbors(cur)) {
                        if (nb < 0 || prev[nb] != -2 || kind[nb] == K_SOLID) continue;
                        prev[nb] = cur;
                        if (comp[nb] >= 0 && find(parent, comp[nb]) == find(parent, main)) {
                            found = nb;
                            break;
                        }
                        queue[tail++] = nb;
                    }
                }
                if (found < 0) continue;
                for (int cur = found; prev[cur] != -1; cur = prev[cur]) {
                    int p = prev[cur];
                    char wall = g[(cy(cur) + cy(p)) / 2][(cx(cur) + cx(p)) / 2];
                    if (wall == '#') openBetween(cur, p, '^');
                    if (g[cy(p)][cx(p)] == '#') g[cy(p)][cx(p)] = '^';
                    if (comp[p] >= 0) union(parent, comp[p], c);
                }
                union(parent, comp[found], c);
            }
        }

        boolean isOutline(int[] e) {
            return (compKind[e[0]] == K_OUT) != (compKind[e[1]] == K_OUT);
        }

        boolean isVault(int c) {
            return compKind[c] == K_ZONE && compKey[c] == t.focalZone;
        }

        boolean isVaultOutline(int[] e) {
            return isOutline(e) && (isVault(e[0]) || isVault(e[1]));
        }

        long pairKey(int[] e) {
            int a = Math.min(e[0], e[1]), b = Math.max(e[0], e[1]);
            return (long) a * compCount + b;
        }

        void openDoor(int[] e, HashMap<Long, Integer> doorsPerPair) {
            char c;
            if (isOutline(e)) {
                c = '^';                       // burn your way into the object
                gates.add(new int[]{e[2], e[3]});
            } else if (isVault(e[0]) || isVault(e[1])) {
                c = '^';                       // the treasure vault is sealed by a tree
            } else {
                c = rnd.nextDouble() < treeDoorChance ? '^' : '.';
            }
            for (int i = 2; i < e.length; i += 2) {
                g[e[i + 1]][e[i]] = c;
            }
            doorsPerPair.merge(pairKey(e), 1, Integer::sum);
        }

        static boolean union(int[] parent, int a, int b) {
            int ra = find(parent, a), rb = find(parent, b);
            if (ra == rb) return false;
            parent[ra] = rb;
            return true;
        }

        static int find(int[] parent, int a) {
            while (parent[a] != a) {
                parent[a] = parent[parent[a]];
                a = parent[a];
            }
            return a;
        }

        // ---------- 6a. tree loops ("a tree instead of a wall") ----------
        void addLoops() {
            int open = 0;
            for (int id = 0; id < N; id++) if (kind[id] == K_OUT || kind[id] == K_ZONE) open++;
            int wanted = (int) Math.round(open * loopFraction);
            for (int tries = 0; wanted > 0 && tries < wanted * 6; tries++) {
                int id = rnd.nextInt(N);
                if (kind[id] != K_OUT && kind[id] != K_ZONE) continue;
                int nb = rnd.nextBoolean()
                        ? (rx(id) + 1 < RW ? id + 1 : -1)
                        : (ry(id) + 1 < RH ? id + RW : -1);
                if (nb < 0 || comp[nb] != comp[id] || isVault(comp[id])) continue;
                int wxCell = (cx(id) + cx(nb)) / 2, wyCell = (cy(id) + cy(nb)) / 2;
                if (g[wyCell][wxCell] != '#') continue;
                g[wyCell][wxCell] = rnd.nextDouble() < 0.7 ? '^' : '.';
                wanted--;
            }
        }

        // ---------- 6b. decorative trees from the template ----------
        void decorate() {
            for (int y = 1; y < H - 1; y++) {
                for (int x = 1; x < W - 1; x++) {
                    if (g[y][x] != '.') continue;
                    double d = t.treeDensity(wx(x), wy(y));
                    if (d > 0 && rnd.nextDouble() < d) g[y][x] = '^';
                }
            }
        }

        // ---------- 7. treasure at the focal point ----------
        int placeTreasure() {
            double fx = t.focalX * scale + ox, fy = t.focalY * scale + oy;
            int best = nearestRoom(fx, fy, 0);
            if (best < 0) best = nearestRoom(fx, fy, 1);
            if (best < 0) best = nearestRoom(fx, fy, 2);
            if (best < 0) best = nearestRoom(fx, fy, 3);
            g[cy(best)][cx(best)] = '$';
            return best;
        }

        /** level 0: vault room, 1: any labyrinth room in the object, 2: any room in the object, 3: anything. */
        int nearestRoom(double fx, double fy, int level) {
            int best = -1;
            double bestD = Double.MAX_VALUE;
            for (int id = 0; id < N; id++) {
                if (kind[id] == K_SOLID || kind[id] == K_BAND) continue;
                boolean ok;
                switch (level) {
                    case 0: ok = kind[id] == K_ZONE && cls[id] == t.focalZone; break;
                    case 1: ok = kind[id] == K_ZONE; break;
                    case 2: ok = kind[id] != K_OUT; break;
                    default: ok = true;
                }
                if (!ok) continue;
                double dx = cx(id) - fx, dy = cy(id) - fy;
                double d = dx * dx + dy * dy;
                if (d < bestD) {
                    bestD = d;
                    best = id;
                }
            }
            return best;
        }

        // ---------- 8. portals ----------
        int degree(int id) {
            int x = cx(id), y = cy(id), d = 0;
            if (g[y][x + 1] != '#') d++;
            if (g[y][x - 1] != '#') d++;
            if (g[y + 1][x] != '#') d++;
            if (g[y - 1][x] != '#') d++;
            return d;
        }

        boolean isPlain(int id) {
            char c = g[cy(id)][cx(id)];
            return c == '.' || c == '^';
        }

        void placePortals(int treasure) {
            int rooms = 0;
            for (int id = 0; id < N; id++) if (kind[id] != K_SOLID) rooms++;
            if (rooms < 40) return;
            int budget = Math.min(26, 1 + rooms / 150);
            int detours = diff == 1 ? 0 : (diff == 2 ? (budget >= 3 ? 1 : 0) : Math.min(5, budget / 2));
            int helpful = budget - detours;

            boolean[] used = new boolean[N];
            used[treasure] = true;

            // dead ends (leaves) are the only safe places for entrances
            List<Integer> outLeaves = new ArrayList<>();
            List<Integer> inLeaves = new ArrayList<>();
            List<Integer> outRooms = new ArrayList<>();
            for (int id = 0; id < N; id++) {
                if (kind[id] == K_SOLID || kind[id] == K_BAND || id == treasure) continue;
                if (kind[id] == K_OUT && isPlain(id)) outRooms.add(id);
                if (g[cy(id)][cx(id)] != '.' || degree(id) != 1) continue;
                if (kind[id] == K_OUT) outLeaves.add(id);
                else if (kind[id] == K_ZONE && !isVault(comp[id])) inLeaves.add(id);
            }
            Collections.shuffle(outLeaves, rnd);
            Collections.shuffle(inLeaves, rnd);
            Collections.shuffle(outRooms, rnd);

            char letter = 'a';
            List<double[]> markers = new ArrayList<>(t.markers);
            Collections.shuffle(markers, rnd);

            // helpful portals: outside dead end -> landmark inside the object
            for (double[] m : markers) {
                if (helpful <= 0 || letter > 'z' || outLeaves.isEmpty()) break;
                int exit = nearestFree(m[0] * scale + ox, m[1] * scale + oy, used);
                if (exit < 0) continue;
                int entrances = diff == 1 ? 2 : (diff == 2 ? 1 + rnd.nextInt(2) : 1);
                int placed = 0;
                while (placed < entrances && !outLeaves.isEmpty()) {
                    int ent = outLeaves.remove(outLeaves.size() - 1);
                    if (used[ent] || ent == exit) continue;
                    used[ent] = true;
                    g[cy(ent)][cx(ent)] = letter;
                    placed++;
                }
                if (placed == 0) break;
                used[exit] = true;
                g[cy(exit)][cx(exit)] = Character.toUpperCase(letter);
                letter++;
                helpful--;
            }
            // detour portals: dead end inside the object -> back outside (never a dead trap:
            // the outside is connected to everything, see noPlaceToGetStuck)
            for (int i = 0; i < detours && letter <= 'z'; i++) {
                int ent = -1, exit = -1;
                while (!inLeaves.isEmpty() && ent < 0) {
                    int c = inLeaves.remove(inLeaves.size() - 1);
                    if (!used[c]) ent = c;
                }
                while (!outRooms.isEmpty() && exit < 0) {
                    int c = outRooms.remove(outRooms.size() - 1);
                    if (!used[c] && isPlain(c) && c != ent) exit = c;
                }
                if (ent < 0 || exit < 0) break;
                used[ent] = used[exit] = true;
                g[cy(ent)][cx(ent)] = letter;
                g[cy(exit)][cx(exit)] = Character.toUpperCase(letter);
                letter++;
            }
        }

        int nearestFree(double fx, double fy, boolean[] used) {
            int best = -1;
            double bestD = Double.MAX_VALUE;
            for (int id = 0; id < N; id++) {
                if (kind[id] == K_SOLID || kind[id] == K_BAND || kind[id] == K_OUT || used[id] || !isPlain(id)) continue;
                if (kind[id] == K_ZONE && isVault(comp[id])) continue;
                double dx = cx(id) - fx, dy = cy(id) - fy;
                double d = dx * dx + dy * dy;
                if (d < bestD) {
                    bestD = d;
                    best = id;
                }
            }
            return best;
        }

        // ---------- 9. start far from the treasure, then verify ----------
        void placeStartAndVerify(int treasure) {
            int[] dist = walkDistances(cx(treasure), cy(treasure));
            int start = pickStart(dist, true);
            if (start < 0) start = pickStart(dist, false);
            if (start < 0) throw new IllegalStateException("Maze too small to place a start.");
            g[cy(start)][cx(start)] = '*';

            if (!solvable(cx(start), cy(start)) || !noPlaceToGetStuck(cx(start), cy(start))) {
                // Should never happen; remove portal entrances as a last resort.
                for (char[] row : g) {
                    for (int x = 0; x < row.length; x++) {
                        if (row[x] >= 'a' && row[x] <= 'z') row[x] = '.';
                    }
                }
                if (!solvable(cx(start), cy(start)) || !noPlaceToGetStuck(cx(start), cy(start))) {
                    throw new IllegalStateException("Generated maze is not solvable.");
                }
            }
            snap("5 Treasure, portals and start");
        }

        static boolean standable(char c) {
            return c != '#' && !(c >= 'a' && c <= 'z');   // you never stand on an entrance
        }

        /**
         * True if every cell the player can reach from the start can still reach the
         * treasure. Backward BFS from the treasure over the one-way move graph marks
         * the cells that can finish; forward BFS from the start must stay inside them.
         */
        boolean noPlaceToGetStuck(int sx, int sy) {
            List<List<Integer>> entrances = new ArrayList<>();
            for (int i = 0; i < 26; i++) entrances.add(new ArrayList<>());
            int treasure = -1;
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    char c = g[y][x];
                    if (c >= 'a' && c <= 'z') entrances.get(c - 'a').add(y * W + x);
                    if (c == '$') treasure = y * W + x;
                }
            }
            int[] dx = {1, -1, 0, 0}, dy = {0, 0, 1, -1};
            boolean[] canFinish = new boolean[W * H];
            ArrayDeque<Integer> q = new ArrayDeque<>();
            canFinish[treasure] = true;
            q.add(treasure);
            while (!q.isEmpty()) {
                int v = q.poll();
                int vx = v % W, vy = v / W;
                // walking: any standable neighbour u can step into v
                for (int k = 0; k < 4; k++) {
                    int ux = vx + dx[k], uy = vy + dy[k];
                    if (ux < 0 || uy < 0 || ux >= W || uy >= H) continue;
                    int u = uy * W + ux;
                    if (!canFinish[u] && standable(g[uy][ux])) {
                        canFinish[u] = true;
                        q.add(u);
                    }
                }
                // teleporting: if v is exit 'X', anyone next to an entrance 'x' lands here
                char c = g[vy][vx];
                if (c >= 'A' && c <= 'Z') {
                    for (int e : entrances.get(c - 'A')) {
                        for (int k = 0; k < 4; k++) {
                            int ux = e % W + dx[k], uy = e / W + dy[k];
                            if (ux < 0 || uy < 0 || ux >= W || uy >= H) continue;
                            int u = uy * W + ux;
                            if (!canFinish[u] && standable(g[uy][ux])) {
                                canFinish[u] = true;
                                q.add(u);
                            }
                        }
                    }
                }
            }
            // forward: everything reachable from the start must be able to finish
            int[] exitPos = new int[26];
            java.util.Arrays.fill(exitPos, -1);
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    char c = g[y][x];
                    if (c >= 'A' && c <= 'Z') exitPos[c - 'A'] = y * W + x;
                }
            }
            boolean[] seen = new boolean[W * H];
            seen[sy * W + sx] = true;
            q.add(sy * W + sx);
            while (!q.isEmpty()) {
                int p = q.poll();
                if (!canFinish[p]) return false;
                if (p == treasure) continue;
                int x = p % W, y = p / W;
                for (int k = 0; k < 4; k++) {
                    int nx = x + dx[k], ny = y + dy[k];
                    if (nx < 0 || ny < 0 || nx >= W || ny >= H || g[ny][nx] == '#') continue;
                    int dest = ny * W + nx;
                    char c = g[ny][nx];
                    if (c >= 'a' && c <= 'z') dest = exitPos[c - 'a'];
                    if (dest >= 0 && !seen[dest]) {
                        seen[dest] = true;
                        q.add(dest);
                    }
                }
            }
            return true;
        }

        int pickStart(int[] dist, boolean outsideOnly) {
            int max = -1;
            for (int id = 0; id < N; id++) {
                if (okStart(id, dist, outsideOnly)) max = Math.max(max, dist[cy(id) * W + cx(id)]);
            }
            if (max <= 0) return -1;
            List<Integer> far = new ArrayList<>();
            for (int id = 0; id < N; id++) {
                if (okStart(id, dist, outsideOnly) && dist[cy(id) * W + cx(id)] >= 0.75 * max) far.add(id);
            }
            return far.get(rnd.nextInt(far.size()));
        }

        boolean okStart(int id, int[] dist, boolean outsideOnly) {
            if (kind[id] == K_SOLID || (outsideOnly && kind[id] != K_OUT)) return false;
            return g[cy(id)][cx(id)] == '.' && dist[cy(id) * W + cx(id)] > 0;
        }

        /** Walking distance (in cells) from (sx, sy); portal entrances are treated as blocked. */
        int[] walkDistances(int sx, int sy) {
            int[] dist = new int[W * H];
            java.util.Arrays.fill(dist, -1);
            ArrayDeque<Integer> q = new ArrayDeque<>();
            dist[sy * W + sx] = 0;
            q.add(sy * W + sx);
            int[] dx = {1, -1, 0, 0}, dy = {0, 0, 1, -1};
            while (!q.isEmpty()) {
                int p = q.poll();
                int x = p % W, y = p / W;
                for (int k = 0; k < 4; k++) {
                    int nx = x + dx[k], ny = y + dy[k];
                    if (nx < 0 || ny < 0 || nx >= W || ny >= H) continue;
                    char c = g[ny][nx];
                    if (c == '#' || (c >= 'a' && c <= 'z')) continue;
                    if (dist[ny * W + nx] != -1) continue;
                    dist[ny * W + nx] = dist[p] + 1;
                    q.add(ny * W + nx);
                }
            }
            return dist;
        }

        /** BFS with the game's rules: walls block, trees can be burnt, entrances teleport. */
        boolean solvable(int sx, int sy) {
            int[] exitPos = new int[26];
            java.util.Arrays.fill(exitPos, -1);
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    char c = g[y][x];
                    if (c >= 'A' && c <= 'Z') exitPos[c - 'A'] = y * W + x;
                }
            }
            boolean[] seen = new boolean[W * H];
            ArrayDeque<Integer> q = new ArrayDeque<>();
            seen[sy * W + sx] = true;
            q.add(sy * W + sx);
            int[] dx = {1, -1, 0, 0}, dy = {0, 0, 1, -1};
            while (!q.isEmpty()) {
                int p = q.poll();
                int x = p % W, y = p / W;
                if (g[y][x] == '$') return true;
                for (int k = 0; k < 4; k++) {
                    int nx = x + dx[k], ny = y + dy[k];
                    if (nx < 0 || ny < 0 || nx >= W || ny >= H) continue;
                    char c = g[ny][nx];
                    if (c == '#') continue;
                    int dest = ny * W + nx;
                    if (c >= 'a' && c <= 'z') {
                        dest = exitPos[c - 'a'];
                        if (dest < 0) continue;
                    }
                    if (!seen[dest]) {
                        seen[dest] = true;
                        q.add(dest);
                    }
                }
            }
            return false;
        }
    }

    // =====================================================================
    //  Geometry helpers
    // =====================================================================

    static double jit(Random r, double amount) {
        return (r.nextDouble() * 2 - 1) * amount;
    }

    static boolean inEllipse(double x, double y, double cx, double cy, double rx, double ry) {
        double dx = (x - cx) / rx, dy = (y - cy) / ry;
        return dx * dx + dy * dy <= 1;
    }

    static double segDist(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay;
        double len2 = dx * dx + dy * dy;
        double s = len2 == 0 ? 0 : ((px - ax) * dx + (py - ay) * dy) / len2;
        s = Math.max(0, Math.min(1, s));
        double qx = ax + s * dx - px, qy = ay + s * dy - py;
        return Math.sqrt(qx * qx + qy * qy);
    }

    static boolean inPoly(double x, double y, double[] xs, double[] ys) {
        boolean in = false;
        for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
            if ((ys[i] > y) != (ys[j] > y)
                    && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) {
                in = !in;
            }
        }
        return in;
    }

    // =====================================================================
    //  Templates
    //  World coordinates: x in [-aspect, aspect], y in [-1, 1], y points down.
    // =====================================================================

    abstract static class Template {
        final double aspect;
        /** World units per grid cell (set by the builder before sampling). */
        double cell = 0.05;
        double focalX, focalY;
        int focalZone = Integer.MIN_VALUE;
        final List<double[]> markers = new ArrayList<>();

        Template(double aspect) {
            this.aspect = aspect;
        }

        /** Zone of a world point: OUTSIDE, PATH, SOLID or a positive zone id. */
        abstract int zone(double x, double y);

        /** Chance (0..1) that an open cell at this point becomes a decorative tree. */
        double treeDensity(double x, double y) {
            return 0;
        }

        /** Called once the resolution (cell) is known. */
        void finish() {
        }

        /** Half-thickness for a drawn line so it stays 4-connected at this resolution. */
        double band(double minWorld, double slope) {
            return Math.max(minWorld, (1 + Math.abs(slope)) * cell * 1.05);
        }

        /** Points just inside the silhouette, found by walking out from a center. */
        void outlineMarkers(int count, double cx, double cy, double phase) {
            for (int k = 0; k < count; k++) {
                double a = phase + 2 * Math.PI * k / count;
                double lastX = cx, lastY = cy;
                for (double d = 0; d < 2.5; d += 0.01) {
                    double x = cx + d * Math.cos(a), y = cy + d * Math.sin(a);
                    int z = zone(x, y);
                    if (z == OUTSIDE) break;
                    if (z > 0) {
                        lastX = x;
                        lastY = y;
                    }
                }
                markers.add(new double[]{lastX, lastY});
            }
        }
    }

    // ---------------------------------------------------------------------
    //  Easter egg (easy): wavy / zig-zag stripes, polka-dot portals,
    //  a medallion vault in the middle, a band of "flowers", grass below.
    // ---------------------------------------------------------------------
    static final class Egg extends Template {
        final double[] sy = new double[4], amp = new double[4], per = new double[4], phase = new double[4];
        final int[] style = new int[4];
        double[] half = new double[4];
        final double medY, medR;
        final int flowerBand;

        Egg(Random r) {
            super(0.8);
            double[] base = {-0.62, -0.30, 0.30, 0.62};
            for (int i = 0; i < 4; i++) {
                sy[i] = base[i] + jit(r, 0.04);
                style[i] = r.nextInt(3);                 // 0 straight, 1 zig-zag, 2 wave
                amp[i] = style[i] == 0 ? 0 : 0.05 + jit(r, 0.015);
                per[i] = 0.22 + r.nextDouble() * 0.12;
                phase[i] = r.nextDouble();
            }
            medY = jit(r, 0.04);
            medR = 0.17 + jit(r, 0.02);
            flowerBand = r.nextBoolean() ? 0 : 4;
            focalX = 0;
            focalY = medY;
            focalZone = 40;
            double y1 = (sy[0] + sy[1]) / 2, y3 = (sy[2] + sy[3]) / 2;
            for (double x : new double[]{-0.4, 0, 0.4}) {
                markers.add(new double[]{x + jit(r, 0.05), y1});
                markers.add(new double[]{x + jit(r, 0.05), y3});
            }
        }

        @Override
        void finish() {
            for (int i = 0; i < 4; i++) {
                double slope = style[i] == 1 ? 4 * amp[i] / per[i] : 2 * Math.PI * amp[i] / per[i];
                half[i] = band(0.03, style[i] == 0 ? 0 : slope);
            }
        }

        double stripe(int i, double x) {
            if (style[i] == 0) return sy[i];
            double f = x / per[i] + phase[i];
            if (style[i] == 1) {
                double frac = f - Math.floor(f);
                return sy[i] + amp[i] * (4 * Math.abs(frac - 0.5) - 1);
            }
            return sy[i] + amp[i] * Math.sin(2 * Math.PI * f);
        }

        boolean inEgg(double x, double y) {
            double s = (y - 0.03) / 0.95;
            if (Math.abs(s) > 1) return false;
            double hw = 0.74 * Math.sqrt(1 - s * s) * (1 + 0.18 * s);
            return Math.abs(x) <= hw;
        }

        @Override
        int zone(double x, double y) {
            if (!inEgg(x, y)) return OUTSIDE;
            double r = Math.max(medR, 1.2 * cell);
            if (x * x + (y - medY) * (y - medY) < r * r) return 40;
            int bandIdx = 0;
            for (int i = 0; i < 4; i++) {
                double c = stripe(i, x);
                if (y > c) bandIdx++;
            }
            return 1 + bandIdx;
        }

        @Override
        double treeDensity(double x, double y) {
            if (!inEgg(x, y)) return (y > 0.88 && y < 1.0 && Math.abs(x) < aspect) ? 0.35 : 0;   // grass
            return zone(x, y) == 1 + flowerBand ? 0.30 : 0;        // flower band
        }
    }

    // ---------------------------------------------------------------------
    //  Pumpkin (medium): 3 or 5 lobes whose overlaps draw the ribs,
    //  a jack-o'-lantern face in solid rock, nose vault, tree stem and vine.
    // ---------------------------------------------------------------------
    static final class Pumpkin extends Template {
        final int n;
        final double[] lx, lrx, lry;
        final double ly;
        final double[] eyeLx, eyeLy, eyeRx, eyeRy, noseX, noseY;
        final double sAx, sAy, sBx, sBy;
        final double[] teeth;
        final double[] vineX, vineY;

        Pumpkin(Random r) {
            super(1.25);
            n = r.nextBoolean() ? 3 : 5;
            ly = 0.14 + jit(r, 0.03);
            double spread = (n == 3 ? 0.52 : 0.66) + jit(r, 0.04);
            lx = new double[n];
            lrx = new double[n];
            lry = new double[n];
            for (int i = 0; i < n; i++) {
                double s = -1 + 2.0 * i / (n - 1);
                double a = Math.abs(s);
                lx[i] = s * spread + jit(r, 0.02);
                lrx[i] = (n == 3 ? 0.62 : 0.50) - 0.06 * a + jit(r, 0.03);
                lry[i] = 0.80 - 0.12 * a + jit(r, 0.03);
            }
            double ex = 0.30 + jit(r, 0.03), ew = 0.15 + jit(r, 0.02);
            double eyTop = -0.36 + jit(r, 0.03), eyBase = -0.10 + jit(r, 0.02);
            eyeLx = new double[]{-ex - ew, -ex + ew, -ex + jit(r, 0.05)};
            eyeLy = new double[]{eyBase, eyBase, eyTop};
            eyeRx = new double[]{ex - ew, ex + ew, ex + jit(r, 0.05)};
            eyeRy = new double[]{eyBase, eyBase, eyTop};
            noseX = new double[]{-0.10, 0.10, 0};
            noseY = new double[]{0.13, 0.13, -0.07};
            focalX = 0;
            focalY = 0.05;
            focalZone = 20;
            int toothCount = 1 + r.nextInt(2);
            teeth = toothCount == 1 ? new double[]{jit(r, 0.12)}
                    : new double[]{-0.2 + jit(r, 0.04), 0.2 + jit(r, 0.04)};
            sAx = jit(r, 0.03);
            sAy = -0.55;
            sBx = 0.10 + jit(r, 0.06);
            sBy = -0.93;
            // a curly vine growing from the stem
            int side = r.nextBoolean() ? 1 : -1;
            vineX = new double[8];
            vineY = new double[8];
            for (int i = 0; i < 8; i++) {
                double s = i / 7.0;
                vineX[i] = side * (0.08 + 0.55 * s);
                vineY[i] = -0.72 - 0.16 * Math.sin(Math.PI * s) - 0.05 * s;
            }
        }

        @Override
        void finish() {
            outlineMarkers(8, 0, ly, Math.PI / 8);
        }

        boolean inStem(double x, double y) {
            return segDist(x, y, sAx, sAy, sBx, sBy) < Math.max(0.085, 1.2 * cell);
        }

        boolean inMouth(double x, double y) {
            if (!inEllipse(x, y, 0, 0.24, 0.56, 0.34) || inEllipse(x, y, 0, 0.06, 0.64, 0.31)) return false;
            double topRatio = 1 - (x / 0.64) * (x / 0.64);
            double top = 0.06 + 0.31 * Math.sqrt(Math.max(0, topRatio));
            for (double tx : teeth) {
                if (Math.abs(x - tx) < 0.06 && y < top + 0.10) return false;
            }
            return true;
        }

        @Override
        int zone(double x, double y) {
            int best = -1;
            double bd = 1.0;
            for (int i = 0; i < n; i++) {
                double dx = (x - lx[i]) / lrx[i], dy = (y - ly) / lry[i];
                double d = dx * dx + dy * dy;
                if (d <= bd) {
                    bd = d;
                    best = i;
                }
            }
            if (best < 0) return inStem(x, y) ? 10 : OUTSIDE;
            if (inPoly(x, y, eyeLx, eyeLy) || inPoly(x, y, eyeRx, eyeRy) || inMouth(x, y)) return SOLID;
            if (inPoly(x, y, noseX, noseY) || (x * x + (y - 0.05) * (y - 0.05) < 1.44 * cell * cell)) return 20;
            return 1 + best;
        }

        @Override
        double treeDensity(double x, double y) {
            if (inStem(x, y) && y < ly - 0.6) return 0.9;
            for (int i = 0; i + 1 < vineX.length; i++) {
                if (segDist(x, y, vineX[i], vineY[i], vineX[i + 1], vineY[i + 1]) < 1.1 * cell) return 0.8;
            }
            return 0;
        }
    }

    // ---------------------------------------------------------------------
    //  Christmas tree (medium): 3-4 overlapping tiers, open garlands,
    //  ornament portals, star vault on top, trunk, little forest at the base.
    // ---------------------------------------------------------------------
    static final class ChristmasTree extends Template {
        final int n;
        final double[] top, bot, w, gMid, gTilt;
        final double yTop, yBase, trunkW, starCx, starCy;
        final double[] starX = new double[10], starY = new double[10];
        double gHalf;

        ChristmasTree(Random r) {
            super(0.85);
            n = 3 + r.nextInt(2);
            yTop = -0.70;
            yBase = 0.62 + jit(r, 0.02);
            top = new double[n];
            bot = new double[n];
            w = new double[n];
            gMid = new double[n];
            gTilt = new double[n];
            double seg = (yBase - yTop) / n;
            for (int i = 0; i < n; i++) {
                bot[i] = yTop + seg * (i + 1) + (i < n - 1 ? jit(r, 0.02) : 0);
                top[i] = i == 0 ? yTop : yTop + seg * i - seg * (0.5 + jit(r, 0.06));
                w[i] = 0.28 + 0.5 * (i + 1) / n + jit(r, 0.025);
                gMid[i] = top[i] + (0.55 + jit(r, 0.06)) * (bot[i] - top[i]);
                gTilt[i] = (r.nextBoolean() ? 1 : -1) * (0.08 + r.nextDouble() * 0.06);
            }
            trunkW = 0.11 + jit(r, 0.02);
            starCx = 0;
            starCy = yTop - 0.12;
            double rot = jit(r, 0.15);
            for (int k = 0; k < 10; k++) {
                double a = -Math.PI / 2 + rot + k * Math.PI / 5;
                double rad = k % 2 == 0 ? 0.15 : 0.065;
                starX[k] = starCx + rad * Math.cos(a);
                starY[k] = starCy + rad * Math.sin(a);
            }
            focalX = starCx;
            focalY = starCy;
            focalZone = 30;
            // ornaments
            for (int i = 0; i < n; i++) {
                int count = 2 + r.nextInt(2);
                for (int k = 0; k < count; k++) {
                    double y = top[i] + (0.4 + 0.5 * r.nextDouble()) * (bot[i] - top[i]);
                    double hw = 0.05 + w[i] * (y - top[i]) / (bot[i] - top[i]);
                    markers.add(new double[]{(r.nextDouble() * 1.5 - 0.75) * hw, y});
                }
            }
        }

        @Override
        void finish() {
            gHalf = band(0.025, 0.45);
        }

        int tier(double x, double y) {
            for (int i = 0; i < n; i++) {
                if (y < top[i] || y > bot[i]) continue;
                double hw = 0.05 + w[i] * (y - top[i]) / (bot[i] - top[i]);
                if (Math.abs(x) <= hw) return i;
            }
            return -1;
        }

        @Override
        int zone(double x, double y) {
            double sr = Math.max(0.06, 1.2 * cell);
            if (inPoly(x, y, starX, starY) || (x - starCx) * (x - starCx) + (y - starCy) * (y - starCy) < sr * sr) {
                return 30;
            }
            int i = tier(x, y);
            if (i >= 0) {
                if (i > 0) {
                    double u = x / w[i];
                    double gy = gMid[i] + gTilt[i] * u + 0.07 * u * u;
                    if (Math.abs(y - gy) < gHalf) return PATH;   // garland
                }
                return 1 + i;
            }
            if (Math.abs(x) <= Math.max(trunkW, 1.2 * cell) && y > yBase - 0.05 && y < 0.86) return 15;
            return OUTSIDE;
        }

        @Override
        double treeDensity(double x, double y) {
            boolean ground = y > 0.80 && y < 1.0 && Math.abs(x) > 0.28 && Math.abs(x) < aspect;
            return (ground && zone(x, y) == OUTSIDE) ? 0.22 : 0;
        }
    }

    // ---------------------------------------------------------------------
    //  Augustana Quad (medium), stylized: a rounded lawn crossed by
    //  diagonal sidewalks, a central plaza vault, Old Main with its dome to
    //  the north, halls around it, and a tree-lined edge.
    // ---------------------------------------------------------------------
    static final class Quad extends Template {
        final double LX, LY, rc, plazaR;
        final boolean south, eastWest;
        final double mainW, sideTop, sideBot, libW;
        double pathH, lineH;

        Quad(Random r) {
            super(1.35);
            LX = 1.0 + jit(r, 0.03);
            LY = 0.56 + jit(r, 0.03);
            rc = 0.12;
            plazaR = 0.24 + jit(r, 0.03);
            south = r.nextBoolean();
            eastWest = r.nextBoolean();
            mainW = 0.30 + jit(r, 0.04);
            sideTop = -0.45 + jit(r, 0.05);
            sideBot = 0.35 + jit(r, 0.05);
            libW = 0.40 + jit(r, 0.05);
            focalX = 0;
            focalY = 0;
            focalZone = 50;
            markers.add(new double[]{-LX + 0.12, -LY + 0.1});
            markers.add(new double[]{LX - 0.12, -LY + 0.1});
            markers.add(new double[]{-LX + 0.12, LY - 0.1});
            markers.add(new double[]{LX - 0.12, LY - 0.1});
            markers.add(new double[]{-LX + 0.1, 0});
            markers.add(new double[]{LX - 0.1, 0});
        }

        @Override
        void finish() {
            pathH = band(0.03, LY / LX);
            lineH = 2.1 * cell;
        }

        boolean inLawn(double x, double y) {
            double ax = Math.abs(x), ay = Math.abs(y);
            if (ax > LX || ay > LY) return false;
            if (ax > LX - rc && ay > LY - rc) {
                double dx = ax - (LX - rc), dy = ay - (LY - rc);
                return dx * dx + dy * dy <= rc * rc;
            }
            return true;
        }

        @Override
        int zone(double x, double y) {
            if (!inLawn(x, y)) {
                boolean oldMain = (Math.abs(x) <= mainW && y >= -0.90 && y <= -0.74)
                        || inEllipse(x, y, 0, -0.90, 0.11, 0.11);
                boolean halls = Math.abs(x) >= LX + 0.13 && Math.abs(x) <= LX + 0.30 && y >= sideTop && y <= sideBot;
                boolean library = Math.abs(x) <= libW && y >= 0.74 && y <= 0.90;
                return (oldMain || halls || library) ? SOLID : OUTSIDE;
            }
            double d = Math.sqrt(x * x + y * y);
            double pr = Math.max(plazaR, 4.5 * cell);
            double edge = pathH + lineH;
            if (d < Math.max(pr - edge, 1.2 * cell)) return 50;           // plaza (vault)
            // distance to the nearest sidewalk centre line
            double pd = Math.abs(d - pr);                                  // plaza ring walk
            pd = Math.min(pd, segDist(x, y, -LX, -LY, LX, LY));            // diagonals
            pd = Math.min(pd, segDist(x, y, -LX, LY, LX, -LY));
            if (y < 0) pd = Math.min(pd, Math.abs(x));                     // walk to Old Main
            if (south && y > 0) pd = Math.min(pd, Math.abs(x));
            if (eastWest) pd = Math.min(pd, Math.abs(y));
            if (pd < pathH) return PATH;
            if (pd < edge) return LINE;                                    // sidewalk edge
            int z = 1;
            if (y * LX - x * LY > 0) z += 1;
            if (y * LX + x * LY > 0) z += 2;
            if (x < 0) z += 4;
            return z;
        }

        @Override
        double treeDensity(double x, double y) {
            if (inLawn(x, y)) {
                int z = zone(x, y);
                return z > 0 && z != 50 ? 0.05 : 0;                         // trees on the lawn
            }
            double ax = Math.abs(x), ay = Math.abs(y);
            double gap = 2.6 * cell;
            boolean nearEdge = ax <= LX + gap && ay <= LY + gap;
            return nearEdge ? 0.45 : 0;                                    // tree-lined quad
        }
    }

    // ---------------------------------------------------------------------
    //  Dragon (hard), side view facing right: body, neck, head with horns,
    //  wing with open "bone" corridors, tail with a spade, legs.
    //  The treasure vault is the eye.
    // ---------------------------------------------------------------------
    static final class Dragon extends Template {
        final double bcx, bcy, brx, bry, hx, hy, hrx, hry;
        final double nAx, nAy, nR;
        final double sx, sy;                 // wing shoulder
        final double[] tipX = new double[3], tipY = new double[3], boneAng = new double[3];
        final double[] wingX, wingY;
        final double[] tailX, tailY, tailR;
        final double[] spadeX, spadeY;
        final double[][] legs;
        final double eyeX, eyeY, eyeR;
        double boneH;

        Dragon(Random r) {
            super(1.3);
            bcx = -0.15 + jit(r, 0.03);
            bcy = 0.30 + jit(r, 0.02);
            brx = 0.50 + jit(r, 0.03);
            bry = 0.25 + jit(r, 0.02);
            hx = 0.78 + jit(r, 0.03);
            hy = -0.48 + jit(r, 0.05);
            hrx = 0.21 + jit(r, 0.02);
            hry = 0.14 + jit(r, 0.01);
            nAx = bcx + 0.37;
            nAy = bcy - 0.12;
            nR = 0.12 + jit(r, 0.01);
            eyeX = hx + 0.04;
            eyeY = hy - 0.03;
            eyeR = 0.065;
            focalX = eyeX;
            focalY = eyeY;
            focalZone = 9;

            sx = bcx + 0.10 + jit(r, 0.03);
            sy = bcy - 0.22;
            double lift = jit(r, 0.06);
            tipX[0] = 0.05 + jit(r, 0.05);  tipY[0] = -0.92 + lift;
            tipX[1] = -0.42 + jit(r, 0.05); tipY[1] = -0.80 + lift;
            tipX[2] = -0.80 + jit(r, 0.05); tipY[2] = -0.42 + lift;
            for (int i = 0; i < 3; i++) boneAng[i] = Math.atan2(tipY[i] - sy, tipX[i] - sx);
            double pull = 0.28;
            double m1x = (tipX[0] + tipX[1]) / 2, m1y = (tipY[0] + tipY[1]) / 2;
            double m2x = (tipX[1] + tipX[2]) / 2, m2y = (tipY[1] + tipY[2]) / 2;
            m1x += (sx - m1x) * pull;  m1y += (sy - m1y) * pull;
            m2x += (sx - m2x) * pull;  m2y += (sy - m2y) * pull;
            wingX = new double[]{sx, sx + 0.27, sx + 0.22, tipX[0], m1x, tipX[1], m2x, tipX[2], sx - 0.50};
            wingY = new double[]{sy, sy - 0.04, sy - 0.45, tipY[0], m1y, tipY[1], m2y, tipY[2], sy - 0.12};

            double sway = jit(r, 0.06);
            tailX = new double[]{bcx - brx + 0.08, -0.95, -1.16, -1.20};
            tailY = new double[]{bcy + 0.08, 0.52 + sway, 0.30 + sway, 0.04};
            tailR = new double[]{0.10, 0.08, 0.06};
            spadeX = new double[]{-1.29, -1.11, -1.20};
            spadeY = new double[]{0.07, 0.07, -0.20};

            double backX = bcx - 0.25, frontX = bcx + 0.30;
            legs = new double[][]{
                    {backX, bcy + 0.15, backX - 0.03, 0.82, 0.075},
                    {backX - 0.03, 0.84, backX + 0.13, 0.86, 0.06},
                    {frontX, bcy + 0.12, frontX + 0.08, 0.82, 0.075},
                    {frontX + 0.08, 0.84, frontX + 0.24, 0.86, 0.06}};

            for (int i = 0; i < 3; i++) {
                markers.add(new double[]{tipX[i] + (sx - tipX[i]) * 0.08, tipY[i] + (sy - tipY[i]) * 0.08});
            }
            markers.add(new double[]{-1.20, -0.05});
            markers.add(new double[]{backX + 0.10, 0.85});
            markers.add(new double[]{frontX + 0.20, 0.85});
            markers.add(new double[]{hx - 0.22, hy - 0.33});
        }

        @Override
        void finish() {
            boneH = band(0.02, 1.0);
        }

        double minR(double r) {
            return Math.max(r, 1.2 * cell);
        }

        @Override
        int zone(double x, double y) {
            double er = minR(eyeR);
            if ((x - eyeX) * (x - eyeX) + (y - eyeY) * (y - eyeY) < er * er) return 9;
            if (inEllipse(x, y, hx, hy, hrx, hry)
                    || segDist(x, y, nAx, nAy, hx - 0.10, hy + 0.06) < nR
                    || segDist(x, y, hx, hy + 0.03, hx + 0.36, hy + 0.07) < minR(0.085)
                    || segDist(x, y, hx - 0.08, hy - 0.10, hx - 0.25, hy - 0.38) < minR(0.045)
                    || segDist(x, y, hx + 0.02, hy - 0.12, hx - 0.08, hy - 0.38) < minR(0.04)) {
                return 2;
            }
            if (inPoly(x, y, wingX, wingY)) {
                double a = Math.atan2(y - sy, x - sx);
                if (a > Math.PI / 2) a -= 2 * Math.PI;
                int sector = 0;
                for (double b : boneAng) if (b > a) sector++;
                return 3 + sector;
            }
            if (inEllipse(x, y, bcx, bcy, brx, bry)) return 1;
            for (int i = 0; i < 3; i++) {
                if (segDist(x, y, tailX[i], tailY[i], tailX[i + 1], tailY[i + 1]) < minR(tailR[i])) return 7;
            }
            if (inPoly(x, y, spadeX, spadeY)) return 7;
            for (double[] l : legs) {
                if (segDist(x, y, l[0], l[1], l[2], l[3]) < minR(l[4])) return 8;
            }
            return OUTSIDE;
        }

        @Override
        double treeDensity(double x, double y) {
            boolean ground = y > 0.92 && y < 1.0 && Math.abs(x) < aspect;
            return ground && zone(x, y) == OUTSIDE ? 0.3 : 0;      // forest floor
        }
    }
}
