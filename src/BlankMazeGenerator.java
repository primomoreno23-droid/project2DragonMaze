import java.util.Random;

/**
 * Generates a simple "blank" maze consisting of an entirely open room
 * enclosed by stone walls on the borders, with a random starting location
 * and a random treasure location.
 */
public class BlankMazeGenerator implements MazeGenerator {

    @Override
    public MazeGrid generate(long seed, int width, int height) {
        // Validation per requirements
        if (width < 9 || width % 2 == 0) {
            throw new IllegalArgumentException("Width must be odd and >= 9. Got: " + width);
        }
        if (height < 9 || height % 2 == 0) {
            throw new IllegalArgumentException("Height must be odd and >= 9. Got: " + height);
        }

        MazeGrid maze = new MazeGrid(width, height);
        Random random = new Random(seed);

        // 1. Fill the maze grid: solid stone border '#' with entirely open '.' interior
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (x == 0 || x == width - 1 || y == 0 || y == height - 1) {
                    maze.setCell(x, y, '#');
                } else {
                    maze.setCell(x, y, '.');
                }
            }
        }

        // Available range for random placement (strictly on inner, non-border cells)
        int innerWidth = width - 2;
        int innerHeight = height - 2;

        // 2. Select a random starting coordinate on the walkable inner field (offset by +1 for border)
        int startX = 1 + random.nextInt(innerWidth);
        int startY = 1 + random.nextInt(innerHeight);
        maze.setCell(startX, startY, '*');

        // 3. Select a unique, random treasure coordinate that doesn't overlap the start
        int treasureX, treasureY;
        do {
            treasureX = 1 + random.nextInt(innerWidth);
            treasureY = 1 + random.nextInt(innerHeight);
        } while (treasureX == startX && treasureY == startY);

        maze.setCell(treasureX, treasureY, '$');

        // 4. Initialize internal start, treasure, and portal maps
        maze.rebuildSpecialCellMaps();

        return maze;
    }
}