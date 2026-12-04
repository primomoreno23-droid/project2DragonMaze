import java.io.*;
import java.util.*;

/**
 * Represents a rectangular maze consisting of MazeCell objects.
 *
 * Cells are stored as grid[row][column].
 *
 * Portal entrances are lowercase letters.
 * Portal exits are matching uppercase letters.
 */
public class MazeGrid {

    private final int width;
    private final int height;

    private final MazeCell[][] grid;

    // Maps an uppercase portal letter to its exit cell.
    private final HashMap<String, MazeCell> portalExits;

    // Maps a lowercase portal letter to all its entrance cells.
    private final HashMap<String, List<MazeCell>> portalEntrances;

    private MazeCell start;
    private MazeCell treasure;

    /**
     * Creates an empty maze of the specified dimensions.
     */
    public MazeGrid(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException(
                    "Maze dimensions must be positive."
            );
        }

        this.width = width;
        this.height = height;

        grid = new MazeCell[height][width];

        portalExits = new HashMap<>();
        portalEntrances = new HashMap<>();
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    /**
     * Returns the cell at column x, row y.
     */
    public MazeCell getCell(int x, int y) {
        if (!isInBounds(x, y)) {
            throw new IndexOutOfBoundsException("Cell coordinates out of bounds: (" + x + ", " + y + ") for grid with width=" + width + " and height=" + height);
        }
        return grid[y][x];
    }

    /**
     * Replaces the cell at column x, row y.
     */
    public void setCell(int x, int y, char type) {
        if (!isInBounds(x, y)) {
            throw new IndexOutOfBoundsException();
        }

        MazeCell cell = new MazeCell(x, y, type);
        grid[y][x] = cell;
    }

    public boolean isInBounds(int x, int y) {
        return x >= 0 && x < width &&
                y >= 0 && y < height;
    }

    public MazeCell getStart() {
        return start;
    }

    public MazeCell getTreasure() {
        return treasure;
    }

    /**
     * Returns the exit cell for the specified portal.
     *
     * Example: getPortalExit("A")
     */
    public MazeCell getPortalExit(String letter) {
        return portalExits.get(letter);
    }

    /**
     * Returns all entrance cells for the specified portal.
     *
     * Example: getPortalEntrances("a")
     */
    public List<MazeCell> getPortalEntrances(String letter) {
        return portalEntrances.getOrDefault(
                letter, Collections.emptyList()
        );
    }

    /**
     * Returns the exit cell corresponding to an entrance cell.
     *
     * Example: entering portal 'a' transports the player to 'A'.
     */
    public MazeCell getPortalDestination(MazeCell entrance) {
        if (entrance == null || !entrance.isPortalEntrance()) {
            return null;
        }

        String exitLetter =
                Character.toString(entrance.getType()).toUpperCase() + "";

        return portalExits.get(exitLetter);
    }

    /**
     * Burns down a tree, turning it into ordinary open space.
     *
     * Returns true if a tree was successfully burned.
     */
    public boolean burnTree(int x, int y) {
        MazeCell cell = getCell(x, y);

        if (cell == null || !cell.isTree()) {
            return false;
        }

        cell.setType('.');
        return true;
    }

    /**
     * Reads a maze from a text file.
     *
     * Each line represents one row of the maze.
     */
    public static MazeGrid readFromFile(String filename)
            throws IOException {

        List<String> lines = new ArrayList<>();

        try (BufferedReader reader =
                     new BufferedReader(new FileReader(filename))) {

            String line;

            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty()) {
                    lines.add(line);
                }
            }
        }

        if (lines.isEmpty()) {
            throw new IOException("Maze file is empty.");
        }

        int height = lines.size();
        int width = lines.get(0).length();

        MazeGrid maze = new MazeGrid(width, height);

        // Read each character into its corresponding cell.
        for (int y = 0; y < height; y++) {
            String line = lines.get(y);

            if (line.length() != width) {
                throw new IOException(
                        "Maze rows must all have the same width."
                );
            }

            for (int x = 0; x < width; x++) {
                char type = line.charAt(x);

                if (!MazeCell.isValidType(type)) {
                    throw new IOException(
                            "Invalid character '" + type +
                                    "' at (" + x + ", " + y + ")"
                    );
                }

                maze.grid[y][x] =
                        new MazeCell(x, y, type);
            }
        }

        maze.rebuildSpecialCellMaps();

        return maze;
    }

    /**
     * Scans the grid and builds the portal maps.
     * Also identifies the start and treasure cells.
     */
    public void rebuildSpecialCellMaps() {

        portalExits.clear();
        portalEntrances.clear();

        start = null;
        treasure = null;

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {

                MazeCell cell = grid[y][x];

                if (cell.isStart()) {
                    if (start != null) {
                        throw new IllegalArgumentException(
                                "Maze contains multiple start locations."
                        );
                    }
                    start = cell;
                }

                if (cell.isTreasure()) {
                    if (treasure != null) {
                        throw new IllegalArgumentException(
                                "Maze contains multiple treasures."
                        );
                    }
                    treasure = cell;
                }

                if (cell.isPortalExit()) {
                    String key = cell.getType() + "";

                    if (portalExits.containsKey(key)) {
                        throw new IllegalArgumentException(
                                "Duplicate portal exit: " + key
                        );
                    }

                    if (portalExits.size() >= 26) {
                        throw new IllegalArgumentException(
                                "Maze cannot contain more than 26 portals."
                        );
                    }

                    portalExits.put(key, cell);
                }

                if (cell.isPortalEntrance()) {
                    String key =
                            cell.getType() + "";

                    portalEntrances.putIfAbsent(
                            key, new ArrayList<>()
                    );

                    portalEntrances.get(key).add(cell);
                }
            }
        }

        // Verify that every entrance has a matching exit.
        for (String entrance : portalEntrances.keySet()) {
            String exit = entrance.toUpperCase();

            if (!portalExits.containsKey(exit)) {
                throw new IllegalArgumentException(
                        "Portal entrance '" + entrance +
                                "' has no matching exit '" + exit + "'."
                );
            }
        }
    }

    /**
     * Writes the maze to a text file.
     */
    public void writeToFile(String filename)
            throws IOException {

        try (BufferedWriter writer =
                     new BufferedWriter(new FileWriter(filename))) {

            for (int y = 0; y < height; y++) {

                for (int x = 0; x < width; x++) {
                    writer.write(grid[y][x].getType());
                }

                writer.newLine();
            }
        }
    }

    /**
     * Prints the maze to the console.
     */
    public void print() {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                System.out.print(grid[y][x]);
            }
            System.out.println();
        }
    }
}
