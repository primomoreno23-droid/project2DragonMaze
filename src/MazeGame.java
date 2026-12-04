import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.*;

/**
 * A simple Swing maze game where you play a dragon.
 * Built on MazeCell / MazeGrid. All images are loaded from the "images" folder.
 *
 * Controls: arrows or W/A/S/D to move; mouse wheel or +/- to zoom; drag to pan;
 * F = fit maze, C = center on player, 1/2/3 = graphics / characters / both,
 * P = follow player, Ctrl+O = open maze, Ctrl+N = new random maze, Ctrl+R = restart.
 *
 * Usage: java MazeGame [mazeFile]
 */
public class MazeGame extends JFrame {

    static final int CELL = 180;                       // native cell size in pixels
    static final Color WORLD_GREEN = new Color(88, 160, 72);
    static final int BURN_MS = 600;                    // how long tree_burning is shown
    static final double MIN_TEXT_CELL = 14;            // smallest cell size (px) where text is legible
    static final double MIN_SCALE = 0.003;
    static final double MAX_SCALE = 4.0;

    static final String[] IMAGE_NAMES = {
            "dragonU", "dragonD", "dragonL", "dragonR", "tree", "tree_burning",
            "tree_burnt", "rock", "portal_entrance", "portal_exit", "treasure"
    };

    /** What to draw for the maze (the dragon is always drawn). */
    enum ViewMode {
        GRAPHICS("Graphics Only"),
        CHARACTERS("Debug Characters Only"),
        BOTH("Graphics with Debug Characters");

        final String label;

        ViewMode(String label) {
            this.label = label;
        }
    }

    enum Dir {
        UP(0, -1, "dragonU"), DOWN(0, 1, "dragonD"), LEFT(-1, 0, "dragonL"), RIGHT(1, 0, "dragonR");

        final int dx, dy;
        final String sprite;

        Dir(int dx, int dy, String sprite) {
            this.dx = dx;
            this.dy = dy;
            this.sprite = sprite;
        }
    }

    /** An image plus a chain of half-size copies, so zoomed-out drawing stays smooth. */
    static final class Sprite {
        private final List<BufferedImage> levels = new ArrayList<>();

        Sprite(BufferedImage base) {
            BufferedImage cur = base;
            levels.add(cur);
            while (cur.getWidth() > 4 && cur.getHeight() > 4) {
                BufferedImage next = new BufferedImage(cur.getWidth() / 2, cur.getHeight() / 2,
                        BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = next.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(cur, 0, 0, next.getWidth(), next.getHeight(), null);
                g.dispose();
                levels.add(next);
                cur = next;
            }
        }

        void draw(Graphics2D g, int x, int y, int w, int h) {
            int lvl = 0;
            while (lvl + 1 < levels.size() && levels.get(lvl + 1).getWidth() >= Math.max(w, h)) {
                lvl++;
            }
            g.drawImage(levels.get(lvl), x, y, w, h, null);
        }
    }

    static Map<String, Sprite> loadSprites() throws IOException {
        Map<String, Sprite> map = new HashMap<>();
        for (String name : IMAGE_NAMES) {
            File f = new File("images", name + ".png");
            BufferedImage img = f.isFile() ? ImageIO.read(f) : null;
            if (img == null) {
                throw new IOException("Could not load image: " + f.getPath());
            }
            map.put(name, new Sprite(img));
        }
        return map;
    }

    // ------------------------------------------------------------------
    // Game panel: game logic + zoomable / pannable view
    // ------------------------------------------------------------------
    static final class GamePanel extends JPanel {

        private final Map<String, Sprite> sprites;
        private final Consumer<String> status;

        // game state
        private MazeGrid maze;
        private boolean[][] burnt;
        private final Set<Integer> burning = new HashSet<>();
        private MazeCell player;
        private Dir facing = Dir.DOWN;
        private int actions;
        private boolean won;
        private int generation;
        private File currentFile;

        // view state
        private double scale = 0.5;
        private double offX, offY;       // screen position of the maze's top-left corner
        private ViewMode viewMode = ViewMode.BOTH;
        private boolean followPlayer;
        private Point dragLast;

        GamePanel(Map<String, Sprite> sprites, Consumer<String> status) {
            this.sprites = sprites;
            this.status = status;
            setPreferredSize(new Dimension(1000, 720));
            setFocusable(true);

            bindMove("UP", Dir.UP);
            bindMove("W", Dir.UP);
            bindMove("DOWN", Dir.DOWN);
            bindMove("S", Dir.DOWN);
            bindMove("LEFT", Dir.LEFT);
            bindMove("A", Dir.LEFT);
            bindMove("RIGHT", Dir.RIGHT);
            bindMove("D", Dir.RIGHT);

            MouseAdapter mouse = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();
                    dragLast = e.getPoint();
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    if (dragLast == null) return;
                    offX += e.getX() - dragLast.x;
                    offY += e.getY() - dragLast.y;
                    dragLast = e.getPoint();
                    clampPan();
                    repaint();
                }

                @Override
                public void mouseWheelMoved(MouseWheelEvent e) {
                    zoomAt(e.getX(), e.getY(), Math.pow(1.15, -e.getPreciseWheelRotation()));
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            addMouseWheelListener(mouse);
        }

        private void bindMove(String key, Dir d) {
            getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(key), "move-" + key);
            getActionMap().put("move-" + key, new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    tryMove(d);
                }
            });
        }

        // ---------------- loading / restarting ----------------

        void loadMaze(File file) throws IOException {
            MazeGrid m = MazeGrid.readFromFile(file.getPath());   // may throw
            if (m.getStart() == null) {
                throw new IOException("Maze has no start cell ('*').");
            }

            generation++;                  // cancels any pending burn timers
            burning.clear();
            maze = m;
            burnt = new boolean[m.getHeight()][m.getWidth()];
            player = m.getStart();
            facing = Dir.DOWN;
            actions = 0;
            won = false;
            currentFile = file;

            fitToWindow();          // zoom out so the whole maze is visible (also updates the status bar)
            requestFocusInWindow();
        }

        void restart() {
            if (currentFile == null) return;
            try {
                loadMaze(currentFile);
            } catch (IOException | IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Restart failed",
                        JOptionPane.ERROR_MESSAGE);
            }
        }

        // ---------------- game logic ----------------

        void tryMove(Dir d) {
            if (maze == null) return;
            facing = d;
            repaint();
            if (won) return;

            int tx = player.getX() + d.dx;
            int ty = player.getY() + d.dy;
            if (!maze.isInBounds(tx, ty)) return;

            MazeCell target = maze.getCell(tx, ty);
            if (!target.isPassable()) return;              // wall

            if (target.isTree()) {                         // burn it: one action, no movement
                int idx = ty * maze.getWidth() + tx;
                if (burning.add(idx)) {
                    actions++;
                    startBurning(tx, ty, idx);
                }
                updateStatus();
                return;
            }

            actions++;
            player = target;
            if (target.isPortalEntrance()) {
                MazeCell dest = maze.getPortalDestination(target);
                if (dest != null) player = dest;
            }
            won = player.isTreasure();

            keepPlayerInView();
            updateStatus();

            if (won) {
                int count = actions;
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
                        "You found the treasure in " + count + " actions!\n"
                                + "Use Game > Restart to play again.",
                        "Treasure!", JOptionPane.INFORMATION_MESSAGE));
            }
        }

        private void startBurning(int x, int y, int idx) {
            int gen = generation;
            Timer t = new Timer(BURN_MS, e -> {
                if (gen != generation) return;      // maze was reloaded meanwhile
                burning.remove(idx);
                maze.burnTree(x, y);                // model: tree -> '.'
                burnt[y][x] = true;                 // view: show burnt tree
                repaint();
                updateStatus();
            });
            t.setRepeats(false);
            t.start();
            repaint();
        }

        // ---------------- camera ----------------

        void setViewMode(ViewMode mode) {
            viewMode = mode;
            repaint();
        }

        void setFollowPlayer(boolean b) {
            followPlayer = b;
            if (b) centerOnPlayer();
        }

        private int viewW() {
            return getWidth() > 0 ? getWidth() : getPreferredSize().width;
        }

        private int viewH() {
            return getHeight() > 0 ? getHeight() : getPreferredSize().height;
        }

        void centerOnPlayer() {
            if (maze == null) return;
            double cs = CELL * scale;
            offX = viewW() / 2.0 - (player.getX() + 0.5) * cs;
            offY = viewH() / 2.0 - (player.getY() + 0.5) * cs;
            clampPan();
            repaint();
        }

        void fitToWindow() {
            if (maze == null) return;
            double sx = viewW() / (double) (maze.getWidth() * CELL);
            double sy = viewH() / (double) (maze.getHeight() * CELL);
            scale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, Math.min(sx, sy) * 0.95));
            double cs = CELL * scale;
            offX = (viewW() - maze.getWidth() * cs) / 2.0;
            offY = (viewH() - maze.getHeight() * cs) / 2.0;
            clampPan();
            updateStatus();
            repaint();
        }

        void zoomBy(double factor) {
            zoomAt(viewW() / 2, viewH() / 2, factor);
        }

        private void zoomAt(int mx, int my, double factor) {
            if (maze == null) return;
            double newScale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, scale * factor));
            double ratio = newScale / scale;
            offX = mx - (mx - offX) * ratio;
            offY = my - (my - offY) * ratio;
            scale = newScale;
            clampPan();
            updateStatus();
            repaint();
        }

        /** Keeps at least a small part of the maze on screen. */
        private void clampPan() {
            double cs = CELL * scale;
            double margin = 60;
            offX = Math.max(-maze.getWidth() * cs + margin, Math.min(viewW() - margin, offX));
            offY = Math.max(-maze.getHeight() * cs + margin, Math.min(viewH() - margin, offY));
        }

        private void keepPlayerInView() {
            double cs = CELL * scale;
            double px = offX + player.getX() * cs;
            double py = offY + player.getY() * cs;
            if (followPlayer || px < 0 || py < 0 || px + cs > viewW() || py + cs > viewH()) {
                centerOnPlayer();
            } else {
                repaint();
            }
        }

        private void updateStatus() {
            if (maze == null) {
                status.accept("No maze loaded - use Game > Open Maze (Ctrl+O)");
                return;
            }
            status.accept(String.format(
                    "Actions: %d   |   Position: (%d, %d)   |   Maze: %d x %d   |   Zoom: %.1f%%%s%s",
                    actions, player.getX(), player.getY(), maze.getWidth(), maze.getHeight(),
                    scale * 100, burning.isEmpty() ? "" : "   |   Burning...",
                    won ? "   |   TREASURE FOUND!" : ""));
        }

        // ---------------- painting ----------------

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setColor(WORLD_GREEN);
            g.fillRect(0, 0, getWidth(), getHeight());

            if (maze == null) {
                g.setColor(Color.WHITE);
                g.drawString("Open a maze file with Game > Open Maze (Ctrl+O)", 30, 50);
                g.dispose();
                return;
            }

            double cs = CELL * scale;
            int x0 = Math.max(0, (int) Math.floor(-offX / cs));
            int y0 = Math.max(0, (int) Math.floor(-offY / cs));
            int x1 = Math.min(maze.getWidth() - 1, (int) Math.floor((getWidth() - offX) / cs));
            int y1 = Math.min(maze.getHeight() - 1, (int) Math.floor((getHeight() - offY) / cs));

            // maze outline
            g.setColor(new Color(40, 90, 35));
            g.setStroke(new BasicStroke(2f));
            g.drawRect((int) Math.round(offX), (int) Math.round(offY),
                    (int) Math.round(maze.getWidth() * cs), (int) Math.round(maze.getHeight() * cs));

            if (x0 <= x1 && y0 <= y1) {
                // In characters-only mode there is nothing to see once the text is too small,
                // so switch to the colored squares as soon as the font becomes unreadable.
                double lowDetailBelow = viewMode == ViewMode.CHARACTERS ? MIN_TEXT_CELL : 4;
                if (cs < lowDetailBelow) {
                    paintLowDetail(g, cs, x0, y0, x1, y1);
                } else {
                    paintDetailed(g, cs, x0, y0, x1, y1);
                }
            }
            g.dispose();
        }

        private void paintDetailed(Graphics2D g, double cs, int x0, int y0, int x1, int y1) {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            boolean drawGraphics = viewMode != ViewMode.CHARACTERS;
            boolean drawText = viewMode != ViewMode.GRAPHICS && cs >= MIN_TEXT_CELL;
            if (drawText) {
                g.setFont(getFont().deriveFont(Font.BOLD, (float) Math.max(8, cs * 0.35)));
            }

            for (int y = y0; y <= y1; y++) {
                int py = (int) Math.round(offY + y * cs);
                int ph = (int) Math.round(offY + (y + 1) * cs) - py;
                for (int x = x0; x <= x1; x++) {
                    int px = (int) Math.round(offX + x * cs);
                    int pw = (int) Math.round(offX + (x + 1) * cs) - px;
                    MazeCell c = maze.getCell(x, y);

                    String name = drawGraphics ? spriteName(c, x, y) : null;
                    if (name != null) {
                        sprites.get(name).draw(g, px, py, pw, ph);
                    }
                    if (drawText) drawCellChar(g, c.getType(), px, py, pw, ph);
                }
            }

            int px = (int) Math.round(offX + player.getX() * cs);
            int py = (int) Math.round(offY + player.getY() * cs);
            int pw = (int) Math.round(offX + (player.getX() + 1) * cs) - px;
            int ph = (int) Math.round(offY + (player.getY() + 1) * cs) - py;
            sprites.get(facing.sprite).draw(g, px, py, pw, ph);
            if (drawText) drawCellChar(g, player.getType(), px, py, pw, ph);
        }

        /** Image for a cell, or null if it has none (open ground). */
        private String spriteName(MazeCell c, int x, int y) {
            if (burning.contains(y * maze.getWidth() + x)) return "tree_burning";
            if (c.isTree()) return "tree";
            if (c.getType() == '#') return "rock";
            if (c.isPortalEntrance()) return "portal_entrance";
            if (c.isPortalExit()) return "portal_exit";
            if (c.isTreasure()) return "treasure";
            if (burnt[y][x]) return "tree_burnt";
            return null;
        }

        private void drawCellChar(Graphics2D g, char ch, int px, int py, int pw, int ph) {
            String s = String.valueOf(ch);
            FontMetrics fm = g.getFontMetrics();
            int tx = px + (pw - fm.stringWidth(s)) / 2;
            int ty = py + (ph - fm.getHeight()) / 2 + fm.getAscent();
            g.setColor(Color.BLACK);
            g.drawString(s, tx + 1, ty + 1);
            g.setColor(Color.YELLOW);
            g.drawString(s, tx, ty);
        }

        /** Cheap colored-rectangle rendering for very zoomed-out views of huge mazes. */
        private void paintLowDetail(Graphics2D g, double cs, int x0, int y0, int x1, int y1) {
            int stride = Math.max(1, (int) Math.floor(1.0 / cs));   // sample cells when tiny

            for (int y = y0 - (y0 % stride); y <= y1; y += stride) {
                int py = (int) Math.round(offY + y * cs);
                int ph = Math.max(1, (int) Math.round(offY + (y + stride) * cs) - py);
                for (int x = x0 - (x0 % stride); x <= x1; x += stride) {
                    Color col = lowDetailColor(maze.getCell(x, y), x, y);
                    if (col == null) continue;
                    int px = (int) Math.round(offX + x * cs);
                    int pw = Math.max(1, (int) Math.round(offX + (x + stride) * cs) - px);
                    g.setColor(col);
                    g.fillRect(px, py, pw, ph);
                }
            }

            int size = (int) Math.max(cs, 6);
            int cx = (int) (offX + (player.getX() + 0.5) * cs) - size / 2;
            int cy = (int) (offY + (player.getY() + 0.5) * cs) - size / 2;
            g.setColor(Color.RED);
            g.fillOval(cx, cy, size, size);
            g.setColor(Color.WHITE);
            g.drawOval(cx, cy, size, size);
        }

        private Color lowDetailColor(MazeCell c, int x, int y) {
            if (burning.contains(y * maze.getWidth() + x)) return new Color(255, 130, 0);
            if (c.isTree()) return new Color(25, 100, 35);
            if (c.getType() == '#') return new Color(120, 120, 125);
            if (c.isPortalEntrance()) return new Color(0x6cc0b4);
            if (c.isPortalExit()) return new Color(0x593256);
            if (c.isTreasure()) return new Color(255, 210, 40);
            return null;                           // open ground and burnt trees
        }
    }

    // ------------------------------------------------------------------
    // Frame / menus
    // ------------------------------------------------------------------
    private final GamePanel panel;
    private final JLabel statusBar = new JLabel(" ");

    // Parameters for random mazes (remembered between uses of the dialog).
    private static final int MIN_MAZE_SIZE = 9;
    private static final int MAX_MAZE_SIZE = 2001;           // must be odd
    private final JSpinner seedSpinner = seedSpinner();
    private final JSpinner widthSpinner = new JSpinner(new OddNumberModel(21, MIN_MAZE_SIZE, MAX_MAZE_SIZE));
    private final JSpinner heightSpinner = new JSpinner(new OddNumberModel(21, MIN_MAZE_SIZE, MAX_MAZE_SIZE));
    private boolean generating;
    private MazeGenerator mazeGenerator = new BlankMazeGenerator();   // default; see setMazeGenerator

    /** A number model that only ever holds odd values (typed even values are bumped up by one). */
    private static final class OddNumberModel extends SpinnerNumberModel {
        OddNumberModel(int value, int min, int max) {
            super(value, min, max, 2);
        }

        @Override
        public void setValue(Object value) {
            int n = ((Number) value).intValue();
            if (n % 2 == 0) n++;
            n = Math.max(((Number) getMinimum()).intValue(),
                    Math.min(((Number) getMaximum()).intValue(), n));
            super.setValue(n);
        }
    }

    private static JSpinner seedSpinner() {
        JSpinner spinner = new JSpinner(new SpinnerNumberModel(
                Long.valueOf(0), Long.valueOf(Long.MIN_VALUE), Long.valueOf(Long.MAX_VALUE), Long.valueOf(1)));
        spinner.setEditor(new JSpinner.NumberEditor(spinner, "0"));     // no thousands separators
        return spinner;
    }

    /** Sets the generator used by "New Random Maze". */
    public void setMazeGenerator(MazeGenerator generator) {
        if (generator == null) {
            throw new IllegalArgumentException("generator must not be null");
        }
        this.mazeGenerator = generator;
    }

    public MazeGame() throws IOException {
        super("Dragon Maze");
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        panel = new GamePanel(loadSprites(), statusBar::setText);
        statusBar.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        add(panel, BorderLayout.CENTER);
        add(statusBar, BorderLayout.SOUTH);
        setJMenuBar(buildMenuBar());

        pack();
        setLocationRelativeTo(null);
    }

    private static JMenuItem item(String text, int key, int mask, Runnable action) {
        JMenuItem mi = new JMenuItem(text);
        mi.setAccelerator(KeyStroke.getKeyStroke(key, mask));
        mi.addActionListener(e -> action.run());
        return mi;
    }

    private JMenuBar buildMenuBar() {
        int ctrl = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();

        JMenu game = new JMenu("Game");
        game.add(item("Open Maze...", KeyEvent.VK_O, ctrl, this::openDialog));
        game.add(item("New Random Maze...", KeyEvent.VK_N, ctrl, this::newRandomMaze));
        game.add(item("Restart", KeyEvent.VK_R, ctrl, panel::restart));

        JCheckBoxMenuItem follow = new JCheckBoxMenuItem("Follow Player");
        follow.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_P, 0));
        follow.addActionListener(e -> panel.setFollowPlayer(follow.isSelected()));

        JMenu view = new JMenu("View");
        ButtonGroup modes = new ButtonGroup();
        int key = KeyEvent.VK_1;
        for (ViewMode mode : ViewMode.values()) {
            JRadioButtonMenuItem rb = new JRadioButtonMenuItem(mode.label, mode == ViewMode.BOTH);
            rb.setAccelerator(KeyStroke.getKeyStroke(key++, 0));
            rb.addActionListener(e -> panel.setViewMode(mode));
            modes.add(rb);
            view.add(rb);
        }
        view.addSeparator();
        view.add(follow);
        view.addSeparator();
        view.add(item("Zoom In", KeyEvent.VK_EQUALS, 0, () -> panel.zoomBy(1.25)));
        view.add(item("Zoom Out", KeyEvent.VK_MINUS, 0, () -> panel.zoomBy(0.8)));
        view.add(item("Fit Maze to Window", KeyEvent.VK_F, 0, panel::fitToWindow));
        view.add(item("Center on Player", KeyEvent.VK_C, 0, panel::centerOnPlayer));

        JMenuBar bar = new JMenuBar();
        bar.add(game);
        bar.add(view);
        return bar;
    }

    /** Asks for the maze parameters, then generates a random maze in the background. */
    private void newRandomMaze() {
        newRandomMaze(true);
    }

    /** @param freshSeed whether to start the dialog with a new random seed */
    private void newRandomMaze(boolean freshSeed) {
        if (generating) return;
        if (freshSeed) seedSpinner.setValue(new java.util.Random().nextLong());

        JPanel form = new JPanel(new GridLayout(0, 2, 10, 6));
        form.add(new JLabel("Seed:"));
        form.add(seedSpinner);
        form.add(new JLabel("Width (odd, at least " + MIN_MAZE_SIZE + "):"));
        form.add(widthSpinner);
        form.add(new JLabel("Height (odd, at least " + MIN_MAZE_SIZE + "):"));
        form.add(heightSpinner);

        if (JOptionPane.showConfirmDialog(this, form, "New Random Maze",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
            return;
        }

        long seed = ((Number) seedSpinner.getValue()).longValue();
        int width = ((Number) widthSpinner.getValue()).intValue();
        int height = ((Number) heightSpinner.getValue()).intValue();

        final MazeGenerator generator = mazeGenerator;   // read here, on the UI thread
        generating = true;
        setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        statusBar.setText("Generating maze...");

        new SwingWorker<File, Void>() {
            @Override
            protected File doInBackground() throws IOException {
                MazeGrid maze = generator.generate(seed, width, height);
                // Save to a temp file so Restart can replay the same maze.
                File file = File.createTempFile("random-maze", ".txt");
                file.deleteOnExit();
                maze.writeToFile(file.getPath());
                return file;
            }

            @Override
            protected void done() {
                generating = false;
                setCursor(Cursor.getDefaultCursor());
                try {
                    panel.loadMaze(get());
                    setTitle("Dragon Maze - random maze (" + width + " x " + height + ", seed " + seed + ")");
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause();
                    boolean badInput = cause instanceof IllegalArgumentException;
                    JOptionPane.showMessageDialog(MazeGame.this, cause.getMessage(),
                            badInput ? "Invalid maze parameters" : "Could not generate maze",
                            JOptionPane.ERROR_MESSAGE);
                    if (badInput) newRandomMaze(false);  // let the user fix the numbers
                } catch (IOException | InterruptedException ex) {
                    JOptionPane.showMessageDialog(MazeGame.this, ex.getMessage(),
                            "Could not load maze", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void openDialog() {
        JFileChooser chooser = new JFileChooser(new File("levels"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            open(chooser.getSelectedFile());
        }
    }

    private void open(File f) {
        try {
            panel.loadMaze(f);
            setTitle("Dragon Maze - " + f.getName());
        } catch (IOException | IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Could not load maze",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    public static void launch(File levelFile, MazeGenerator mazeGen) {
        SwingUtilities.invokeLater(() -> {
            try {
                MazeGame game = new MazeGame();
                game.setVisible(true);
                if (levelFile != null && levelFile.isFile()) {
                    game.open(levelFile);
                } else {
                    //game.openDialog();
                    game.newRandomMaze();
                }
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(null, ex.getMessage(), "Startup error",
                        JOptionPane.ERROR_MESSAGE);
                System.exit(1);
            }
        });
    }
}
