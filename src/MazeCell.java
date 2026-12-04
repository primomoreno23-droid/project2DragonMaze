/**
 * Represents one cell in a maze.
 *
 * Each cell stores its (x,y) coordinates, where x is the
 * column and y is the row.
 */
public class MazeCell {
    private final int x;
    private final int y;
    private char type;

    public MazeCell(int x, int y, char type) {
        this.x = x;
        this.y = y;
        setType(type);
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    public char getType() {
        return type;
    }

    public void setType(char type) {
        if (!isValidType(type)) {
            throw new IllegalArgumentException(
                    "Invalid maze cell character: " + type
            );
        }
        this.type = type;
    }

    /**
     * Returns true if this cell can be entered by the player.
     * Trees are passable, but require an additional action.
     */
    public boolean isPassable() {
        return type != '#';
    }

    /**
     * Returns true if entering this cell requires burning a tree.
     */
    public boolean isTree() {
        return type == '^';
    }

    /**
     * Returns true if this cell is a teleportation entrance.
     */
    public boolean isPortalEntrance() {
        return type >= 'a' && type <= 'z';
    }

    /**
     * Returns true if this cell is a teleportation exit.
     */
    public boolean isPortalExit() {
        return type >= 'A' && type <= 'Z';
    }

    /**
     * Returns true if this cell is a portal (entrance or exit).
     */
    public boolean isPortal() {
        return isPortalEntrance() || isPortalExit();
    }

    /**
     * Returns true if this is the player's starting location.
     */
    public boolean isStart() {
        return type == '*';
    }

    /**
     * Returns true if this cell contains the treasure.
     */
    public boolean isTreasure() {
        return type == '$';
    }

    /**
     * Returns true if this cell is an ordinary open space.
     */
    public boolean isOpen() {
        return type == '.' || type == '*';
    }

    /**
     * Returns whether the character is a valid maze cell type.
     */
    public static boolean isValidType(char type) {
        return type == '.' ||
                type == '^' ||
                type == '#' ||
                type == '*' ||
                type == '$' ||
                (type >= 'a' && type <= 'z') ||
                (type >= 'A' && type <= 'Z');
    }

    @Override
    public String toString() {
        return Character.toString(type);
    }
}
