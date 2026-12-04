import java.io.File;
import java.io.IOException;
import javax.swing.JOptionPane;

public class MainForGameTesting {

    public static void main(String[] args) throws IOException {
        //MazeGenerator gen = new BlankMazeGenerator();

        // Let the player choose which object the maze is based on.
        CreativeMazeGenerator.Shape[] shapes = CreativeMazeGenerator.Shape.values();
        Object[] choices = new Object[shapes.length + 1];
        System.arraycopy(shapes, 0, choices, 0, shapes.length);
        choices[shapes.length] = "Surprise me!";
        Object picked = JOptionPane.showInputDialog(null,
                "Which object should your dragon's maze be based on?\n"
                        + "(Zoom out in the game to see the whole picture.)",
                "Dragon Maze", JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
        if (picked == null) {
            return; // cancelled
        }
        CreativeMazeGenerator.Shape shape =
                picked instanceof CreativeMazeGenerator.Shape ? (CreativeMazeGenerator.Shape) picked : null;
        MazeGenerator gen = new CreativeMazeGenerator(shape);

        // Shapes are clearest at about 81 x 81 and larger.
        MazeGrid maze = gen.generate(1234, 101, 81);
        maze.writeToFile("levels/temp.txt");

        // optionally, launch the game with the generated maze
        MazeGame.launch(new File("levels/temp.txt"), gen);
    }
}
