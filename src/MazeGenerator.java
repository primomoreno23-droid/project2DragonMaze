public interface MazeGenerator {

    /**
     * Generates a maze using the given random seed.
     * @param seed The random seed to use (for reproducibility)
     * @param width The width of the maze (must be odd, and >= 9)
     * @param height The height of the maze (must be odd, and >= 9)
     * @return The generated maze.
     *
     * Note: Calls with the same random seed and same width/height
     * should always produce the same maze.
     */
    public abstract MazeGrid generate(long seed, int width, int height);


}
